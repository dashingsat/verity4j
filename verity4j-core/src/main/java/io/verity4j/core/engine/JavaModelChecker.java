package io.verity4j.core.engine;

import io.verity4j.core.annotation.Absorbing;
import io.verity4j.core.annotation.Action;
import io.verity4j.core.annotation.AlwaysEventually;
import io.verity4j.core.annotation.Eventually;
import io.verity4j.core.annotation.EventuallyAlways;
import io.verity4j.core.annotation.Fairness;
import io.verity4j.core.annotation.Invariant;
import io.verity4j.core.effect.Effect;
import io.verity4j.core.effect.StepResult;
import io.verity4j.core.internal.CanonicalSerializer;
import io.verity4j.core.internal.SafetyEvaluator;
import io.verity4j.core.internal.SafetyEvaluator.IdempotenceFailure;
import io.verity4j.core.internal.SafetyEvaluator.PropertyFailure;
import io.verity4j.core.internal.SpecReflection;
import io.verity4j.core.internal.SpecReflection.GoalMeta;
import io.verity4j.core.internal.SpecReflection.LeadsToMeta;
import io.verity4j.core.internal.SpecReflection.MethodInvoker;
import io.verity4j.core.internal.SpecReflection.NamedMethod;
import io.verity4j.core.internal.SpecReflection.StepInvariantMeta;
import io.verity4j.core.internal.StateImmutabilityValidator;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Predicate;

/**
 * Exhaustive BFS + Emerson-Lei SCC in-memory model checker for pure Java {@code @VerifiedWorkflow}
 * specs, supporting multi-initial states, {@code @StepInvariant}, Weak &amp; Strong Fairness,
 * {@code @AlwaysEventually}, {@code @EventuallyAlways}, partitioned {@code @Symmetric} reduction,
 * and deterministic level-synchronous parallel BFS.
 */
public final class JavaModelChecker {

    private JavaModelChecker() {}

    public static <S> VerificationReport<S> verify(Object specInstance) {
        return verify(specInstance, VerificationOptions.defaults());
    }

    @SuppressWarnings("unchecked")
    public static <S> VerificationReport<S> verify(Object specInstance, VerificationOptions options) {
        if (specInstance == null) {
            throw new IllegalArgumentException("specInstance must not be null");
        }
        if (options == null) {
            throw new IllegalArgumentException("options must not be null");
        }
        if (options.maxStates() <= 0) {
            throw new IllegalArgumentException("options.maxStates() must be > 0, got: " + options.maxStates());
        }
        if (options.workers() <= 0) {
            throw new IllegalArgumentException("options.workers() must be >= 1, got: " + options.workers());
        }

        long startNanos = System.nanoTime();
        Class<?> specClass = specInstance.getClass();
        String workflowName = SpecReflection.resolveWorkflowName(specClass);

        // 1. Discover and canonically sort all reflected methods for 100% deterministic exploration
        List<Method> allMethods = SpecReflection.collectCanonicalMethods(specClass);

        // 2. Find and invoke @InitialState (single S, Set<S>, List<S>, or Stream<S>) + immutability preflight
        Set<Class<?>> allowedValueTypes = options.allowedValueTypes();
        Method initialStateMethod = SpecReflection.findSingleInitialStateMethod(specClass, allMethods);
        List<S> rawInitialStates =
                SpecReflection.resolveInitialStates(specInstance, initialStateMethod, allowedValueTypes);
        Class<S> stateClass = (Class<S>) rawInitialStates.get(0).getClass();

        // 3. Symmetry canonicalizer setup
        SymmetryCanonicalizer<S> canonicalizer = options.symmetryReduction()
                ? SymmetryCanonicalizer.forStateClass(stateClass)
                : SymmetryCanonicalizer.identity();
        boolean useSymmetry = options.symmetryReduction() && canonicalizer.hasSymmetry();

        // Deduplicate & canonically sort initial states
        List<S> initialStates = canonicalizeAndSortInitialStates(rawInitialStates, canonicalizer, useSymmetry);

        // 4. Parse and validate all annotated spec methods before BFS
        List<ActionMeta> actions = parseActions(allMethods, stateClass);
        Map<String, Fairness> fairGroupModes = resolveFairGroupModes(actions);
        List<NamedMethod> invariants = SpecReflection.parseStatePredicates(allMethods, Invariant.class, stateClass);
        List<StepInvariantMeta> stepInvariants = SpecReflection.parseStepInvariants(allMethods, stateClass);
        List<NamedMethod> absorbings = SpecReflection.parseStatePredicates(allMethods, Absorbing.class, stateClass);
        List<NamedMethod> eventuallies = SpecReflection.parseStatePredicates(allMethods, Eventually.class, stateClass);
        List<NamedMethod> alwaysEventuallies =
                SpecReflection.parseStatePredicates(allMethods, AlwaysEventually.class, stateClass);
        List<NamedMethod> eventuallyAlwaysList =
                SpecReflection.parseStatePredicates(allMethods, EventuallyAlways.class, stateClass);
        Map<String, Method> statePredicates = SpecReflection.parseUniqueStatePredicates(allMethods, stateClass);
        List<LeadsToMeta> leadsTos = SpecReflection.parseLeadsTos(specClass, statePredicates);
        List<GoalMeta> goals = SpecReflection.parseGoals(allMethods, stateClass);

        // 5. Level-synchronous BFS exploration (deterministic for workers == 1 and workers > 1)
        Map<S, Integer> stateIds = new LinkedHashMap<>();
        List<S> statesById = new ArrayList<>();
        Map<Integer, List<TransitionEdge<S>>> outgoing = new LinkedHashMap<>();
        Map<Integer, TransitionEdge<S>> parentEdge = new LinkedHashMap<>();
        Map<TransitionEdge<S>, S> rawToStates = useSymmetry ? new IdentityHashMap<>() : null;
        Map<Integer, Integer> depthById = new HashMap<>();
        Set<Integer> initialIdSet = new LinkedHashSet<>();

        List<Violation> violations = new ArrayList<>();
        Set<String> recordedViolationKeys = new HashSet<>();
        Map<String, ExecutionTrace<S>> goalTraces = new LinkedHashMap<>();

        List<Integer> currentLevel = new ArrayList<>(initialStates.size());
        boolean stateLimitHit = false;
        int maxDepth = 0;

        // Check invariants on raw initial states first when symmetry is active
        if (useSymmetry) {
            for (S rawInit : rawInitialStates) {
                ExecutionTrace<S> rawTrace = new ExecutionTrace<>(rawInit, List.of());
                checkInvariants(specInstance, invariants, rawInit, rawTrace, violations, recordedViolationKeys);
            }
        }

        List<S> registeredInitialStates = new ArrayList<>(initialStates.size());
        for (S initState : initialStates) {
            if (statesById.size() >= options.maxStates()) {
                ExecutionTrace<S> trace = new ExecutionTrace<>(
                        registeredInitialStates.isEmpty() ? initState : registeredInitialStates.get(0),
                        List.of());
                recordOnce(
                        violations,
                        recordedViolationKeys,
                        Violation.Kind.STATE_LIMIT,
                        "maxStates",
                        "State limit " + options.maxStates() + " exceeded while registering initial states",
                        trace,
                        List.of());
                stateLimitHit = true;
                break;
            }
            int id = statesById.size();
            stateIds.put(initState, id);
            statesById.add(initState);
            outgoing.put(id, new ArrayList<>());
            depthById.put(id, 0);
            initialIdSet.add(id);
            registeredInitialStates.add(initState);
            currentLevel.add(id);

            ExecutionTrace<S> initialTrace = new ExecutionTrace<>(initState, List.of());
            checkInvariants(specInstance, invariants, initState, initialTrace, violations, recordedViolationKeys);
            checkGoals(specInstance, goals, initState, initialTrace, goalTraces);
        }

        ExecutorService executor = null;
        if (options.workers() > 1) {
            AtomicInteger threadCounter = new AtomicInteger(1);
            executor = Executors.newFixedThreadPool(options.workers(), r -> {
                Thread t = new Thread(r, "v4j-bfs-worker-" + threadCounter.getAndIncrement());
                t.setDaemon(true);
                return t;
            });
        }

        try {
            while (!currentLevel.isEmpty() && !stateLimitHit) {
                List<NodeExpansion<S>> expansions = expandLevel(
                        executor,
                        options.workers(),
                        currentLevel,
                        statesById,
                        specInstance,
                        actions,
                        absorbings,
                        stepInvariants,
                        options.checkIdempotence(),
                        canonicalizer,
                        useSymmetry,
                        allowedValueTypes);

                // Deterministic sequential merge of the entire BFS level
                List<Integer> nextLevel = new ArrayList<>();
                for (NodeExpansion<S> exp : expansions) {
                    int uId = exp.uId;
                    S uState = exp.uState;
                    int uDepth = depthById.get(uId);
                    List<TransitionEdge<S>> uEdges = outgoing.computeIfAbsent(uId, k -> new ArrayList<>());

                    for (EvaluatedTransition<S> tr : exp.transitions) {
                        Integer existingId = stateIds.get(tr.targetState);
                        boolean isNew = (existingId == null);
                        int vId;
                        if (isNew) {
                            if (statesById.size() >= options.maxStates()) {
                                ExecutionTrace<S> traceToU = buildTrace(statesById, initialIdSet, parentEdge, uId);
                                recordOnce(
                                        violations,
                                        recordedViolationKeys,
                                        Violation.Kind.STATE_LIMIT,
                                        "maxStates",
                                        "State limit " + options.maxStates()
                                                + " exceeded while exploring action '" + tr.action.name
                                                + "' from " + uState,
                                        traceToU,
                                        List.of());
                                stateLimitHit = true;
                                break;
                            }
                            vId = statesById.size();
                            stateIds.put(tr.targetState, vId);
                            statesById.add(tr.targetState);
                            outgoing.put(vId, new ArrayList<>());
                            int vDepth = uDepth + 1;
                            depthById.put(vId, vDepth);
                            if (vDepth > maxDepth) {
                                maxDepth = vDepth;
                            }
                        } else {
                            vId = existingId;
                        }

                        TransitionEdge<S> edge = new TransitionEdge<>(
                                uId,
                                vId,
                                uState,
                                tr.targetState,
                                tr.action.name,
                                tr.args,
                                tr.action.fairGroup,
                                tr.effects,
                                tr.note,
                                tr.action.fairness);
                        uEdges.add(edge);
                        if (useSymmetry) {
                            rawToStates.put(edge, tr.rawNext);
                        }

                        if (isNew) {
                            parentEdge.put(vId, edge);
                            nextLevel.add(vId);
                            ExecutionTrace<S> traceToV = buildTrace(statesById, initialIdSet, parentEdge, vId);
                            checkInvariants(
                                    specInstance, invariants, tr.rawNext, traceToV, violations, recordedViolationKeys);
                            if (useSymmetry && !tr.rawNext.equals(tr.targetState)) {
                                checkInvariants(
                                        specInstance,
                                        invariants,
                                        tr.targetState,
                                        traceToV,
                                        violations,
                                        recordedViolationKeys);
                            }
                            checkGoals(specInstance, goals, tr.targetState, traceToV, goalTraces);
                        } else {
                            if (useSymmetry && !tr.rawNext.equals(tr.targetState)) {
                                ExecutionTrace<S> rawTrace = appendRawStep(
                                        buildTrace(statesById, initialIdSet, parentEdge, uId), tr);
                                checkInvariants(
                                        specInstance,
                                        invariants,
                                        tr.rawNext,
                                        rawTrace,
                                        violations,
                                        recordedViolationKeys);
                            }
                            if (hasUnmetTraceGoal(goals, goalTraces)) {
                                ExecutionTrace<S> extendedTrace = appendStep(
                                        buildTrace(statesById, initialIdSet, parentEdge, uId), edge);
                                checkTraceOnlyGoals(specInstance, goals, extendedTrace, goalTraces);
                            }
                        }

                        recordTransitionViolations(
                                exp,
                                tr,
                                statesById,
                                initialIdSet,
                                parentEdge,
                                violations,
                                recordedViolationKeys);
                    }

                    if (stateLimitHit) {
                        break;
                    }
                }

                currentLevel = nextLevel;
            }
        } finally {
            if (executor != null) {
                executor.shutdownNow();
            }
        }

        // Build immutable StateGraph + run DeadEffectAuditor
        Map<Integer, List<TransitionEdge<S>>> immutableOutgoing = new LinkedHashMap<>(outgoing.size() * 2 + 1);
        for (Map.Entry<Integer, List<TransitionEdge<S>>> entry : outgoing.entrySet()) {
            immutableOutgoing.put(entry.getKey(), List.copyOf(entry.getValue()));
        }
        StateGraph<S> baseGraph = new StateGraph<>(
                List.copyOf(registeredInitialStates),
                Collections.unmodifiableMap(stateIds),
                List.copyOf(statesById),
                Collections.unmodifiableMap(immutableOutgoing),
                Collections.unmodifiableMap(parentEdge),
                canonicalizer,
                rawToStates);
        DeadEffectAuditor.AuditResult effectAudit = DeadEffectAuditor.audit(specInstance, baseGraph);
        StateGraph<S> graph = baseGraph.withEffectAudit(
                effectAudit.emittedEffects(),
                effectAudit.deadEffects());

        // 5b. Deterministic simple-path BFS fallback over StateGraph for any unmet trace @Goal
        //     requiring a non-spanning-tree path through an already-visited intermediate state.
        if (!stateLimitHit && hasUnmetTraceGoal(goals, goalTraces)) {
            findUnmetTraceGoals(specInstance, graph, goals, goalTraces, maxDepth);
        }

        // 6. Dead-effect reachability audit
        if (options.checkDeadEffects() && !stateLimitHit) {
            violations.addAll(effectAudit.violations());
        }

        // 7. Liveness checking (Emerson-Lei recursive SCC + combined WF & SF)
        if (options.checkLiveness() && !stateLimitHit) {
            runLivenessChecks(
                    specInstance,
                    graph,
                    eventuallies,
                    leadsTos,
                    alwaysEventuallies,
                    eventuallyAlwaysList,
                    fairGroupModes,
                    violations);
        }

        long elapsedMs = Math.max(0L, (System.nanoTime() - startNanos) / 1_000_000L);
        return new VerificationReport<>(
                workflowName,
                violations.isEmpty(),
                graph.distinctStates(),
                graph.totalTransitions(),
                maxDepth,
                elapsedMs,
                List.copyOf(violations),
                Collections.unmodifiableMap(goalTraces),
                graph);
    }

    // -------------------------------------------------------------------------
    // Per-Level & Per-Node Pure Expansion (Safe for Single-Threaded & Parallel BFS)
    // -------------------------------------------------------------------------

    private static <S> List<NodeExpansion<S>> expandLevel(
            ExecutorService executor,
            int workers,
            List<Integer> currentLevel,
            List<S> statesById,
            Object specInstance,
            List<ActionMeta> actions,
            List<NamedMethod> absorbings,
            List<StepInvariantMeta> stepInvariants,
            boolean checkIdempotence,
            SymmetryCanonicalizer<S> canonicalizer,
            boolean useSymmetry,
            Set<Class<?>> allowedValueTypes) {
        int levelSize = currentLevel.size();
        if (executor != null && levelSize > 1) {
            int taskCount = Math.min(workers, levelSize);
            int chunkSize = (levelSize + taskCount - 1) / taskCount;
            List<Future<List<NodeExpansion<S>>>> futures = new ArrayList<>(taskCount);
            for (int start = 0; start < levelSize; start += chunkSize) {
                final int from = start;
                final int to = Math.min(start + chunkSize, levelSize);
                Callable<List<NodeExpansion<S>>> task = () -> {
                    List<NodeExpansion<S>> batch = new ArrayList<>(to - from);
                    for (int i = from; i < to; i++) {
                        int nodeId = currentLevel.get(i);
                        batch.add(expandNode(
                                specInstance,
                                nodeId,
                                statesById.get(nodeId),
                                actions,
                                absorbings,
                                stepInvariants,
                                checkIdempotence,
                                canonicalizer,
                                useSymmetry,
                                allowedValueTypes));
                    }
                    return batch;
                };
                futures.add(executor.submit(task));
            }
            List<NodeExpansion<S>> expansions = new ArrayList<>(levelSize);
            for (Future<List<NodeExpansion<S>>> future : futures) {
                expansions.addAll(awaitFuture(future));
            }
            return expansions;
        }
        List<NodeExpansion<S>> expansions = new ArrayList<>(levelSize);
        for (int i = 0; i < levelSize; i++) {
            int uId = currentLevel.get(i);
            expansions.add(expandNode(
                    specInstance,
                    uId,
                    statesById.get(uId),
                    actions,
                    absorbings,
                    stepInvariants,
                    checkIdempotence,
                    canonicalizer,
                    useSymmetry,
                    allowedValueTypes));
        }
        return expansions;
    }

    private static <S> NodeExpansion<S> expandNode(
            Object specInstance,
            int uId,
            S uState,
            List<ActionMeta> actions,
            List<NamedMethod> absorbings,
            List<StepInvariantMeta> stepInvariants,
            boolean checkIdempotence,
            SymmetryCanonicalizer<S> canonicalizer,
            boolean useSymmetry,
            Set<Class<?>> allowedValueTypes) {
        List<String> matchingAbsorbings =
                SafetyEvaluator.evaluateMatchingAbsorbings(specInstance, absorbings, uState);
        List<EvaluatedTransition<S>> transitions = new ArrayList<>();

        for (ActionMeta action : actions) {
            for (List<Object> args : action.domainTuples) {
                StepResult<S, ?> result = action.invoker.invokeAction(specInstance, uState, args);
                if (result == null || result.isDisabled()) {
                    continue;
                }
                S rawNext = result.nextState();
                if (rawNext == null) {
                    throw new IllegalStateException(
                            "Enabled @Action '" + action.name + "' returned null nextState from state " + uState);
                }
                if (rawNext != uState) {
                    StateImmutabilityValidator.validateStateRecord(rawNext, allowedValueTypes);
                }

                List<? extends Effect> effects =
                        result.effects() == null ? List.of() : List.copyOf(result.effects());
                String note = result.note() == null ? "" : result.note();

                // Raw-before-canonical evaluation of @StepInvariant, @Absorbing, @Action(idempotent = true)
                boolean isStuttering = rawNext.equals(uState);
                List<PropertyFailure> stepFailures = SafetyEvaluator.evaluateStepInvariants(
                        specInstance, stepInvariants, uState, action.name, rawNext, isStuttering);
                boolean brokeAbsorbing = !matchingAbsorbings.isEmpty() && !isStuttering;
                IdempotenceFailure<S> idempFailure = (checkIdempotence && action.idempotent)
                        ? SafetyEvaluator.checkIdempotenceRaw(
                                specInstance, action.name, action.invoker, rawNext, args, allowedValueTypes)
                        : null;

                S targetState = useSymmetry ? canonicalizer.canonicalize(rawNext) : rawNext;

                transitions.add(new EvaluatedTransition<>(
                        action,
                        args,
                        rawNext,
                        targetState,
                        effects,
                        note,
                        stepFailures,
                        brokeAbsorbing,
                        idempFailure));
            }
        }

        return new NodeExpansion<>(uId, uState, matchingAbsorbings, transitions);
    }

    private static <S> void recordTransitionViolations(
            NodeExpansion<S> exp,
            EvaluatedTransition<S> tr,
            List<S> statesById,
            Set<Integer> initialIdSet,
            Map<Integer, TransitionEdge<S>> parentEdge,
            List<Violation> violations,
            Set<String> recordedViolationKeys) {
        if (!tr.stepInvariantFailures.isEmpty()) {
            ExecutionTrace<S> stepTrace = appendRawStep(
                    buildTrace(statesById, initialIdSet, parentEdge, exp.uId), tr);
            for (PropertyFailure failure : tr.stepInvariantFailures) {
                recordOnce(
                        violations,
                        recordedViolationKeys,
                        Violation.Kind.STEP_INVARIANT,
                        failure.propertyName(),
                        failure.message(),
                        stepTrace,
                        List.of());
            }
        }

        if (tr.brokeAbsorbing) {
            ExecutionTrace<S> violationTrace = appendRawStep(
                    buildTrace(statesById, initialIdSet, parentEdge, exp.uId), tr);
            for (String absName : exp.matchingAbsorbings) {
                recordOnce(
                        violations,
                        recordedViolationKeys,
                        Violation.Kind.ABSORBING,
                        absName,
                        "Absorbing state " + exp.uState + " satisfying @" + absName
                                + " mutated to " + tr.rawNext + " via action '" + tr.action.name + "'",
                        violationTrace,
                        List.of());
            }
        }

        if (tr.idempotenceFailure != null) {
            ExecutionTrace<S> afterFirst = appendRawStep(
                    buildTrace(statesById, initialIdSet, parentEdge, exp.uId), tr);
            List<TraceStep<S>> stepsWithBoth = new ArrayList<>(afterFirst.steps().size() + 1);
            stepsWithBoth.addAll(afterFirst.steps());
            stepsWithBoth.add(tr.idempotenceFailure.secondStep());
            ExecutionTrace<S> idempTrace = new ExecutionTrace<>(
                    afterFirst.initialState(), List.copyOf(stepsWithBoth));
            recordOnce(
                    violations,
                    recordedViolationKeys,
                    Violation.Kind.IDEMPOTENCE,
                    tr.action.name,
                    tr.idempotenceFailure.reason(),
                    idempTrace,
                    List.of());
        }
    }

    private static <S> void runLivenessChecks(
            Object specInstance,
            StateGraph<S> graph,
            List<NamedMethod> eventuallies,
            List<LeadsToMeta> leadsTos,
            List<NamedMethod> alwaysEventuallies,
            List<NamedMethod> eventuallyAlwaysList,
            Map<String, Fairness> fairGroupModes,
            List<Violation> violations) {
        for (NamedMethod ev : eventuallies) {
            Predicate<S> targetQ = s -> ev.invoker().invokeBoolean1(specInstance, s);
            violations.addAll(LivenessChecker.checkEventually(graph, ev.name(), targetQ, fairGroupModes));
        }
        for (LeadsToMeta lt : leadsTos) {
            Predicate<S> fromP = s -> lt.fromInvoker().invokeBoolean1(specInstance, s);
            Predicate<S> toQ = s -> lt.toInvoker().invokeBoolean1(specInstance, s);
            violations.addAll(LivenessChecker.checkLeadsTo(graph, lt.propertyName(), fromP, toQ, fairGroupModes));
        }
        for (NamedMethod ae : alwaysEventuallies) {
            Predicate<S> targetP = s -> ae.invoker().invokeBoolean1(specInstance, s);
            violations.addAll(LivenessChecker.checkAlwaysEventually(graph, ae.name(), targetP, fairGroupModes));
        }
        for (NamedMethod ea : eventuallyAlwaysList) {
            Predicate<S> targetP = s -> ea.invoker().invokeBoolean1(specInstance, s);
            violations.addAll(LivenessChecker.checkEventuallyAlways(graph, ea.name(), targetP, fairGroupModes));
        }
    }

    private static <T> T awaitFuture(Future<T> future) {
        try {
            return future.get();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("Parallel BFS worker interrupted", e);
        } catch (ExecutionException e) {
            Throwable cause = e.getCause();
            if (cause instanceof RuntimeException re) {
                throw re;
            }
            if (cause instanceof Error err) {
                throw err;
            }
            throw new IllegalStateException("Parallel BFS worker failed: " + cause.getMessage(), cause);
        }
    }

    // -------------------------------------------------------------------------
    // Spec Action Parsing & Initial-State Canonicalization
    // -------------------------------------------------------------------------

    private static <S> List<S> canonicalizeAndSortInitialStates(
            List<S> rawInitialStates,
            SymmetryCanonicalizer<S> canonicalizer,
            boolean useSymmetry) {
        List<S> mapped = new ArrayList<>(rawInitialStates.size());
        for (S raw : rawInitialStates) {
            mapped.add(useSymmetry ? canonicalizer.canonicalize(raw) : raw);
        }
        mapped.sort(Comparator.comparing(CanonicalSerializer::serialize));
        Set<S> deduped = new LinkedHashSet<>(mapped);
        return new ArrayList<>(deduped);
    }

    private static List<ActionMeta> parseActions(List<Method> methods, Class<?> stateClass) {
        List<ActionMeta> actions = new ArrayList<>();
        for (Method m : methods) {
            Action ann = m.getAnnotation(Action.class);
            if (ann == null) {
                continue;
            }
            if (m.getParameterCount() < 1 || !m.getParameterTypes()[0].isAssignableFrom(stateClass)) {
                throw new IllegalArgumentException(
                        "@Action method '" + m.getName() + "' must accept state type " + stateClass.getSimpleName()
                                + " as its first parameter");
            }
            String actionName = ann.name().isBlank() ? m.getName() : ann.name();

            Fairness effectiveFairness = ann.fairness();

            String fairGroup = null;
            if (effectiveFairness != Fairness.NONE) {
                fairGroup = ann.fairGroup().isBlank() ? actionName : ann.fairGroup();
            }

            List<List<Object>> tuples = DomainEnumerator.enumerate(m);
            actions.add(new ActionMeta(
                    actionName, m, SpecReflection.invokerFor(m), ann.idempotent(), effectiveFairness, fairGroup, tuples));
        }
        actions.sort(Comparator.comparing((ActionMeta a) -> a.name)
                .thenComparing(a -> a.method.getName())
                .thenComparing(a -> SpecReflection.paramTypesKey(a.method)));
        return actions;
    }

    private static Map<String, Fairness> resolveFairGroupModes(List<ActionMeta> actions) {
        Map<String, Fairness> modes = new LinkedHashMap<>();
        for (ActionMeta action : actions) {
            if (action.fairness == Fairness.NONE || action.fairGroup == null) {
                continue;
            }
            Fairness existing = modes.putIfAbsent(action.fairGroup, action.fairness);
            if (existing != null && existing != action.fairness) {
                throw new IllegalArgumentException(
                        "Conflicting fairness modes declared for fairGroup '" + action.fairGroup
                                + "': both " + existing + " and " + action.fairness);
            }
        }
        return modes;
    }

    // -------------------------------------------------------------------------
    // Invariant, Goal & Trace Helpers
    // -------------------------------------------------------------------------

    private static <S> void checkInvariants(
            Object specInstance,
            List<NamedMethod> invariants,
            S state,
            ExecutionTrace<S> trace,
            List<Violation> violations,
            Set<String> recordedKeys) {
        for (PropertyFailure failure : SafetyEvaluator.evaluateInvariants(specInstance, invariants, state)) {
            recordOnce(
                    violations,
                    recordedKeys,
                    Violation.Kind.INVARIANT,
                    failure.propertyName(),
                    failure.message(),
                    trace,
                    List.of());
        }
    }

    private static <S> void checkGoals(
            Object specInstance,
            List<GoalMeta> goals,
            S state,
            ExecutionTrace<S> trace,
            Map<String, ExecutionTrace<S>> goalTraces) {
        for (GoalMeta goal : goals) {
            if (goalTraces.containsKey(goal.name())) {
                continue;
            }
            boolean satisfied = goal.takesTrace()
                    ? goal.invoker().invokeBoolean1(specInstance, trace)
                    : goal.invoker().invokeBoolean1(specInstance, state);
            if (satisfied) {
                goalTraces.put(goal.name(), trace);
            }
        }
    }

    private static <S> boolean hasUnmetTraceGoal(
            List<GoalMeta> goals,
            Map<String, ExecutionTrace<S>> goalTraces) {
        for (GoalMeta goal : goals) {
            if (goal.takesTrace() && !goalTraces.containsKey(goal.name())) {
                return true;
            }
        }
        return false;
    }

    private static <S> void checkTraceOnlyGoals(
            Object specInstance,
            List<GoalMeta> goals,
            ExecutionTrace<S> trace,
            Map<String, ExecutionTrace<S>> goalTraces) {
        for (GoalMeta goal : goals) {
            if (!goal.takesTrace() || goalTraces.containsKey(goal.name())) {
                continue;
            }
            if (goal.invoker().invokeBoolean1(specInstance, trace)) {
                goalTraces.put(goal.name(), trace);
            }
        }
    }

    private static <S> void findUnmetTraceGoals(
            Object specInstance,
            StateGraph<S> graph,
            List<GoalMeta> goals,
            Map<String, ExecutionTrace<S>> goalTraces,
            int maxGraphDepth) {
        int maxPathDepth = Math.min(Math.max(maxGraphDepth + 4, 8), 24);
        int maxExpansions = 25_000;
        int expansions = 0;

        java.util.ArrayDeque<PathNode<S>> queue = new java.util.ArrayDeque<>();
        for (S initState : graph.initialStates()) {
            Integer initId = graph.stateIds().get(initState);
            if (initId != null) {
                Set<Integer> visited = new HashSet<>();
                visited.add(initId);
                queue.add(new PathNode<>(initId, initState, List.of(), visited));
            }
        }

        while (!queue.isEmpty() && expansions < maxExpansions && hasUnmetTraceGoal(goals, goalTraces)) {
            PathNode<S> cur = queue.poll();
            if (cur.steps.size() >= maxPathDepth) {
                continue;
            }
            expansions++;

            for (TransitionEdge<S> edge : graph.outgoing(cur.stateId)) {
                int nextId = edge.toId();
                List<TraceStep<S>> nextSteps = new ArrayList<>(cur.steps.size() + 1);
                nextSteps.addAll(cur.steps);
                nextSteps.add(new TraceStep<>(
                        edge.actionName(),
                        edge.args(),
                        edge.toState(),
                        edge.effects(),
                        edge.note()));
                List<TraceStep<S>> immutableSteps = List.copyOf(nextSteps);
                ExecutionTrace<S> candidateTrace = new ExecutionTrace<>(cur.initialState, immutableSteps);

                checkTraceOnlyGoals(specInstance, goals, candidateTrace, goalTraces);
                if (!hasUnmetTraceGoal(goals, goalTraces)) {
                    return;
                }

                // Only enqueue non-stuttering simple paths (never revisit an earlier state on this path)
                if (nextId != cur.stateId && !cur.visitedIds.contains(nextId) && immutableSteps.size() < maxPathDepth) {
                    Set<Integer> nextVisited = new HashSet<>(cur.visitedIds);
                    nextVisited.add(nextId);
                    queue.add(new PathNode<>(nextId, cur.initialState, immutableSteps, nextVisited));
                }
            }
        }
    }

    private record PathNode<S>(
            int stateId,
            S initialState,
            List<TraceStep<S>> steps,
            Set<Integer> visitedIds) {}

    private static <S> ExecutionTrace<S> buildTrace(
            List<S> statesById,
            Set<Integer> initialIdSet,
            Map<Integer, TransitionEdge<S>> parentEdge,
            int stateId) {
        List<TraceStep<S>> steps = new ArrayList<>();
        int cur = stateId;
        while (!initialIdSet.contains(cur)) {
            TransitionEdge<S> edge = parentEdge.get(cur);
            if (edge == null) {
                break;
            }
            steps.add(new TraceStep<>(
                    edge.actionName(),
                    edge.args(),
                    edge.toState(),
                    edge.effects(),
                    edge.note()));
            cur = edge.fromId();
        }
        Collections.reverse(steps);
        return new ExecutionTrace<>(statesById.get(cur), List.copyOf(steps));
    }

    private static <S> ExecutionTrace<S> appendStep(
            ExecutionTrace<S> prefix,
            TransitionEdge<S> edge) {
        List<TraceStep<S>> steps = new ArrayList<>(prefix.steps().size() + 1);
        steps.addAll(prefix.steps());
        steps.add(new TraceStep<>(
                edge.actionName(),
                edge.args(),
                edge.toState(),
                edge.effects(),
                edge.note()));
        return new ExecutionTrace<>(prefix.initialState(), List.copyOf(steps));
    }

    private static <S> ExecutionTrace<S> appendRawStep(
            ExecutionTrace<S> prefix,
            EvaluatedTransition<S> tr) {
        List<TraceStep<S>> steps = new ArrayList<>(prefix.steps().size() + 1);
        steps.addAll(prefix.steps());
        steps.add(new TraceStep<>(
                tr.action.name,
                tr.args,
                tr.rawNext,
                tr.effects,
                tr.note));
        return new ExecutionTrace<>(prefix.initialState(), List.copyOf(steps));
    }

    private static <S> void recordOnce(
            List<Violation> violations,
            Set<String> recordedKeys,
            Violation.Kind kind,
            String propertyName,
            String message,
            ExecutionTrace<S> prefix,
            List<TraceStep<?>> cycle) {
        String key = kind.name() + ":" + propertyName;
        if (recordedKeys.add(key)) {
            violations.add(new Violation(kind, propertyName, message, prefix, cycle));
        }
    }

    private record ActionMeta(
            String name,
            Method method,
            MethodInvoker invoker,
            boolean idempotent,
            Fairness fairness,
            String fairGroup,
            List<List<Object>> domainTuples) {}

    private record EvaluatedTransition<S>(
            ActionMeta action,
            List<Object> args,
            S rawNext,
            S targetState,
            List<? extends Effect> effects,
            String note,
            List<PropertyFailure> stepInvariantFailures,
            boolean brokeAbsorbing,
            IdempotenceFailure<S> idempotenceFailure) {}

    private record NodeExpansion<S>(
            int uId,
            S uState,
            List<String> matchingAbsorbings,
            List<EvaluatedTransition<S>> transitions) {}
}
