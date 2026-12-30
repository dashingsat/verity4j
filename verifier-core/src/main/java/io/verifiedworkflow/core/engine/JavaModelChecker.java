package io.verifiedworkflow.core.engine;

import io.verifiedworkflow.core.annotation.Absorbing;
import io.verifiedworkflow.core.annotation.Action;
import io.verifiedworkflow.core.annotation.AlwaysEventually;
import io.verifiedworkflow.core.annotation.Eventually;
import io.verifiedworkflow.core.annotation.EventuallyAlways;
import io.verifiedworkflow.core.annotation.Fairness;
import io.verifiedworkflow.core.annotation.Goal;
import io.verifiedworkflow.core.annotation.InitialState;
import io.verifiedworkflow.core.annotation.Invariant;
import io.verifiedworkflow.core.annotation.LeadsTo;
import io.verifiedworkflow.core.annotation.StatePredicate;
import io.verifiedworkflow.core.annotation.StepInvariant;
import io.verifiedworkflow.core.annotation.VerifiedWorkflow;
import io.verifiedworkflow.core.effect.Effect;
import io.verifiedworkflow.core.effect.StepResult;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.RecordComponent;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.Comparator;
import java.util.EnumMap;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Hashtable;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.LinkedList;
import java.util.List;
import java.util.Map;
import java.util.PriorityQueue;
import java.util.Set;
import java.util.Stack;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.Vector;
import java.util.WeakHashMap;
import java.util.concurrent.Callable;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentSkipListMap;
import java.util.concurrent.ConcurrentSkipListSet;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CopyOnWriteArraySet;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Predicate;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/**
 * Exhaustive BFS + Emerson-Lei SCC in-memory model checker for pure Java {@code @VerifiedWorkflow}
 * specs, supporting multi-initial states, {@code @StepInvariant}, Weak & Strong Fairness,
 * {@code @AlwaysEventually}, {@code @EventuallyAlways}, partitioned {@code @Symmetric} reduction,
 * and deterministic level-synchronous parallel BFS.
 */
public final class JavaModelChecker {

    private static final Set<Class<?>> MUTABLE_COLLECTION_TYPES = Set.of(
            ArrayList.class,
            LinkedList.class,
            Vector.class,
            Stack.class,
            ArrayDeque.class,
            PriorityQueue.class,
            CopyOnWriteArrayList.class,
            HashSet.class,
            LinkedHashSet.class,
            TreeSet.class,
            CopyOnWriteArraySet.class,
            ConcurrentSkipListSet.class,
            HashMap.class,
            LinkedHashMap.class,
            TreeMap.class,
            Hashtable.class,
            IdentityHashMap.class,
            WeakHashMap.class,
            EnumMap.class,
            ConcurrentHashMap.class,
            ConcurrentSkipListMap.class);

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
        String workflowName = resolveWorkflowName(specClass);

        // 1. Discover and canonically sort all reflected methods for 100% deterministic exploration
        List<Method> allMethods = collectCanonicalMethods(specClass);

        // 2. Find and invoke @InitialState (single S, Set<S>, List<S>, or Stream<S>) + immutability preflight
        Method initialStateMethod = findSingleInitialStateMethod(specClass, allMethods);
        List<S> rawInitialStates = resolveInitialStates(specInstance, initialStateMethod);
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
        List<NamedMethod> invariants = parseStatePredicates(allMethods, Invariant.class, stateClass);
        List<StepInvariantMeta> stepInvariants = parseStepInvariants(allMethods, stateClass);
        List<NamedMethod> absorbings = parseStatePredicates(allMethods, Absorbing.class, stateClass);
        List<NamedMethod> eventuallies = parseStatePredicates(allMethods, Eventually.class, stateClass);
        List<NamedMethod> alwaysEventuallies = parseStatePredicates(allMethods, AlwaysEventually.class, stateClass);
        List<NamedMethod> eventuallyAlwaysList = parseStatePredicates(allMethods, EventuallyAlways.class, stateClass);
        Map<String, Method> statePredicates = parseUniqueStatePredicates(allMethods, stateClass);
        List<LeadsToMeta> leadsTos = parseLeadsTos(specClass, statePredicates);
        List<GoalMeta> goals = parseGoals(allMethods, stateClass);

        // 5. Level-synchronous BFS exploration (deterministic for workers == 1 and workers > 1)
        Map<S, Integer> stateIds = new LinkedHashMap<>();
        List<S> statesById = new ArrayList<>();
        Map<Integer, List<TransitionEdge<S>>> outgoing = new LinkedHashMap<>();
        Map<Integer, TransitionEdge<S>> parentEdge = new LinkedHashMap<>();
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
                Thread t = new Thread(r, "vw-bfs-worker-" + threadCounter.getAndIncrement());
                t.setDaemon(true);
                return t;
            });
        }

        try {
            while (!currentLevel.isEmpty() && !stateLimitHit) {
                List<NodeExpansion<S>> expansions;
                if (executor != null && currentLevel.size() > 1) {
                    List<Future<NodeExpansion<S>>> futures = new ArrayList<>(currentLevel.size());
                    for (int uId : currentLevel) {
                        final int nodeId = uId;
                        final S nodeState = statesById.get(nodeId);
                        Callable<NodeExpansion<S>> task = () -> expandNode(
                                specInstance,
                                nodeId,
                                nodeState,
                                actions,
                                absorbings,
                                stepInvariants,
                                options.checkIdempotence(),
                                canonicalizer,
                                useSymmetry);
                        futures.add(executor.submit(task));
                    }
                    expansions = new ArrayList<>(futures.size());
                    for (Future<NodeExpansion<S>> future : futures) {
                        expansions.add(awaitFuture(future));
                    }
                } else {
                    expansions = new ArrayList<>(currentLevel.size());
                    for (int uId : currentLevel) {
                        expansions.add(expandNode(
                                specInstance,
                                uId,
                                statesById.get(uId),
                                actions,
                                absorbings,
                                stepInvariants,
                                options.checkIdempotence(),
                                canonicalizer,
                                useSymmetry));
                    }
                }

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

                        if (isNew) {
                            parentEdge.put(vId, edge);
                            nextLevel.add(vId);
                            ExecutionTrace<S> traceToV = buildTrace(statesById, initialIdSet, parentEdge, vId);
                            // Check invariants on rawNext (and targetState if distinct under symmetry)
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

                        // Step invariants (evaluated raw-before-canonical)
                        if (!tr.stepInvariantFailures.isEmpty()) {
                            ExecutionTrace<S> stepTrace = appendRawStep(
                                    buildTrace(statesById, initialIdSet, parentEdge, uId), tr);
                            for (StepInvariantFailure failure : tr.stepInvariantFailures) {
                                recordOnce(
                                        violations,
                                        recordedViolationKeys,
                                        Violation.Kind.STEP_INVARIANT,
                                        failure.propertyName,
                                        failure.message,
                                        stepTrace,
                                        List.of());
                            }
                        }

                        // REQ-CORE-008: Absorbing terminal state check (evaluated raw-before-canonical)
                        if (tr.brokeAbsorbing) {
                            ExecutionTrace<S> violationTrace = appendRawStep(
                                    buildTrace(statesById, initialIdSet, parentEdge, uId), tr);
                            for (String absName : exp.matchingAbsorbings) {
                                recordOnce(
                                        violations,
                                        recordedViolationKeys,
                                        Violation.Kind.ABSORBING,
                                        absName,
                                        "Absorbing state " + uState + " satisfying @" + absName
                                                + " mutated to " + tr.rawNext + " via action '" + tr.action.name + "'",
                                        violationTrace,
                                        List.of());
                            }
                        }

                        // REQ-CORE-007: First-class idempotence check (evaluated raw-before-canonical)
                        if (tr.idempotenceFailure != null) {
                            ExecutionTrace<S> afterFirst = appendRawStep(
                                    buildTrace(statesById, initialIdSet, parentEdge, uId), tr);
                            List<TraceStep<S>> stepsWithBoth = new ArrayList<>(afterFirst.steps().size() + 1);
                            stepsWithBoth.addAll(afterFirst.steps());
                            stepsWithBoth.add(tr.idempotenceFailure.secondStep);
                            ExecutionTrace<S> idempTrace = new ExecutionTrace<>(
                                    afterFirst.initialState(), List.copyOf(stepsWithBoth));
                            recordOnce(
                                    violations,
                                    recordedViolationKeys,
                                    Violation.Kind.IDEMPOTENCE,
                                    tr.action.name,
                                    tr.idempotenceFailure.reason,
                                    idempTrace,
                                    List.of());
                        }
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
                canonicalizer);
        DeadEffectAuditor.AuditResult effectAudit = DeadEffectAuditor.audit(specInstance, baseGraph);
        StateGraph<S> graph = baseGraph.withEffectAudit(
                effectAudit.emittedEffects(),
                effectAudit.deadEffects());

        // 6. Dead-effect reachability audit
        if (options.checkDeadEffects() && !stateLimitHit) {
            violations.addAll(effectAudit.violations());
        }

        // 7. Liveness checking (Emerson-Lei recursive SCC + combined WF & SF)
        if (options.checkLiveness() && !stateLimitHit) {
            for (NamedMethod ev : eventuallies) {
                Predicate<S> targetQ = s -> invokeBooleanPredicate(specInstance, ev.method, s);
                violations.addAll(LivenessChecker.checkEventually(graph, ev.name, targetQ, fairGroupModes));
            }
            for (LeadsToMeta lt : leadsTos) {
                Predicate<S> fromP = s -> invokeBooleanPredicate(specInstance, lt.fromMethod, s);
                Predicate<S> toQ = s -> invokeBooleanPredicate(specInstance, lt.toMethod, s);
                violations.addAll(LivenessChecker.checkLeadsTo(graph, lt.propertyName, fromP, toQ, fairGroupModes));
            }
            for (NamedMethod ae : alwaysEventuallies) {
                Predicate<S> targetP = s -> invokeBooleanPredicate(specInstance, ae.method, s);
                violations.addAll(LivenessChecker.checkAlwaysEventually(graph, ae.name, targetP, fairGroupModes));
            }
            for (NamedMethod ea : eventuallyAlwaysList) {
                Predicate<S> targetP = s -> invokeBooleanPredicate(specInstance, ea.method, s);
                violations.addAll(LivenessChecker.checkEventuallyAlways(graph, ea.name, targetP, fairGroupModes));
            }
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
    // Per-Node Pure Expansion (Safe for Single-Threaded & Parallel BFS)
    // -------------------------------------------------------------------------

    private static <S> NodeExpansion<S> expandNode(
            Object specInstance,
            int uId,
            S uState,
            List<ActionMeta> actions,
            List<NamedMethod> absorbings,
            List<StepInvariantMeta> stepInvariants,
            boolean checkIdempotence,
            SymmetryCanonicalizer<S> canonicalizer,
            boolean useSymmetry) {
        List<String> matchingAbsorbings = evaluateAbsorbings(specInstance, absorbings, uState);
        List<EvaluatedTransition<S>> transitions = new ArrayList<>();

        for (ActionMeta action : actions) {
            for (List<Object> args : action.domainTuples) {
                StepResult<S, ?> result = invokeAction(specInstance, action.method, uState, args);
                if (result == null || result.isDisabled()) {
                    continue;
                }
                S rawNext = result.nextState();
                if (rawNext == null) {
                    throw new IllegalStateException(
                            "Enabled @Action '" + action.name + "' returned null nextState from state " + uState);
                }

                List<? extends Effect> effects =
                        result.effects() == null ? List.of() : List.copyOf(result.effects());
                String note = result.note() == null ? "" : result.note();

                // Raw-before-canonical evaluation of @StepInvariant
                boolean isStuttering = rawNext.equals(uState);
                List<StepInvariantFailure> stepFailures = evaluateStepInvariants(
                        specInstance, stepInvariants, uState, action.name, rawNext, isStuttering);

                // Raw-before-canonical evaluation of @Absorbing
                boolean brokeAbsorbing = !matchingAbsorbings.isEmpty() && !isStuttering;

                // Raw-before-canonical evaluation of @Action(idempotent = true)
                IdempotenceFailure<S> idempFailure = null;
                if (checkIdempotence && action.idempotent) {
                    idempFailure = checkIdempotenceRaw(specInstance, action, rawNext, args);
                }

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

    private static <S> List<StepInvariantFailure> evaluateStepInvariants(
            Object specInstance,
            List<StepInvariantMeta> stepInvariants,
            S prevState,
            String actionName,
            S nextState,
            boolean isStuttering) {
        if (stepInvariants.isEmpty()) {
            return List.of();
        }
        List<StepInvariantFailure> failures = null;
        for (StepInvariantMeta si : stepInvariants) {
            if (isStuttering && !si.includeStuttering) {
                continue;
            }
            try {
                Object res = si.takesActionName
                        ? invokeMethod(specInstance, si.method, prevState, actionName, nextState)
                        : invokeMethod(specInstance, si.method, prevState, nextState);
                if (!(res instanceof Boolean b)) {
                    throw new IllegalStateException(
                            "@StepInvariant method '" + si.method.getName() + "' returned non-boolean value: " + res);
                }
                if (!b) {
                    if (failures == null) {
                        failures = new ArrayList<>();
                    }
                    failures.add(new StepInvariantFailure(
                            si.name,
                            "Step invariant '" + si.name + "' failed on transition " + prevState
                                    + " --[" + actionName + "]--> " + nextState));
                }
            } catch (RuntimeException ex) {
                if (failures == null) {
                    failures = new ArrayList<>();
                }
                failures.add(new StepInvariantFailure(
                        si.name,
                        "Step invariant '" + si.name + "' threw exception on transition " + prevState
                                + " --[" + actionName + "]--> " + nextState + ": " + ex.getMessage()));
            }
        }
        return failures == null ? List.of() : failures;
    }

    private static <S> IdempotenceFailure<S> checkIdempotenceRaw(
            Object specInstance,
            ActionMeta action,
            S rawNext,
            List<Object> args) {
        StepResult<S, ?> second = invokeAction(specInstance, action.method, rawNext, args);
        boolean becameDisabled = (second == null || second.isDisabled());
        if (!becameDisabled && second.nextState() == null) {
            throw new IllegalStateException(
                    "Enabled @Action '" + action.name
                            + "' returned null nextState on second (idempotence) invocation from " + rawNext);
        }
        if (becameDisabled || !second.nextState().equals(rawNext)) {
            TraceStep<S> secondStep = becameDisabled
                    ? new TraceStep<>(
                            action.name,
                            args,
                            rawNext,
                            List.of(),
                            "disabled on second invocation")
                    : new TraceStep<>(
                            action.name,
                            args,
                            second.nextState(),
                            second.effects() == null ? List.of() : List.copyOf(second.effects()),
                            second.note() == null ? "" : second.note());
            String reason = becameDisabled
                    ? "Action '" + action.name + "' became disabled on second invocation from " + rawNext
                    : "Action '" + action.name + "' changed state on second invocation: "
                            + rawNext + " -> " + second.nextState();
            return new IdempotenceFailure<>(reason, secondStep);
        }
        return null;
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
    // Initial State Resolution & Structural Preflight
    // -------------------------------------------------------------------------

    @SuppressWarnings("unchecked")
    private static <S> List<S> resolveInitialStates(Object specInstance, Method initialStateMethod) {
        Object raw = invokeMethod(specInstance, initialStateMethod);
        if (raw == null) {
            throw new IllegalStateException("@InitialState returned null; workflow state must be a non-null record");
        }

        List<Object> rawElements;
        if (!raw.getClass().isRecord() && raw instanceof Stream<?> stream) {
            try (stream) {
                rawElements = new ArrayList<>();
                stream.forEach(rawElements::add);
            }
        } else if (!raw.getClass().isRecord() && (raw instanceof Set<?> || raw instanceof List<?>)) {
            rawElements = new ArrayList<>((Collection<?>) raw);
        } else {
            rawElements = List.of(raw);
        }

        if (rawElements.isEmpty()) {
            throw new IllegalStateException(
                    "@InitialState method '" + initialStateMethod.getName() + "' returned an empty collection/stream");
        }

        List<S> validated = new ArrayList<>(rawElements.size());
        Class<?> expectedStateClass = null;
        for (Object elem : rawElements) {
            validateInitialStatePreflight(elem);
            if (expectedStateClass == null) {
                expectedStateClass = elem.getClass();
            } else if (!expectedStateClass.equals(elem.getClass())) {
                throw new IllegalStateException(
                        "@InitialState returned mixed state record types: "
                                + expectedStateClass.getName() + " and " + elem.getClass().getName());
            }
            validated.add((S) elem);
        }
        return validated;
    }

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

    private static void validateInitialStatePreflight(Object initialState) {
        if (initialState == null) {
            throw new IllegalStateException("@InitialState returned null; workflow state must be a non-null record");
        }
        if (!initialState.getClass().isRecord()) {
            throw new IllegalStateException(
                    "Workflow state must be a Java record, got: " + initialState.getClass().getName());
        }
        validateImmutableRecursive(initialState, "", new IdentityHashMap<>());
    }

    private static void validateImmutableRecursive(
            Object value,
            String path,
            IdentityHashMap<Object, Boolean> visited) {
        if (value == null) {
            return;
        }
        Class<?> cls = value.getClass();
        String location = path.isEmpty() ? cls.getSimpleName() : path;

        if (cls.isArray()) {
            throw new IllegalStateException(
                    "Workflow state component '" + location + "' is an array ("
                            + cls.getComponentType().getSimpleName()
                            + "[]), which breaks value equality in Java records");
        }

        if (isMutableCollectionOrMap(cls)) {
            throw new IllegalStateException(
                    "Workflow state component '" + location + "' contains mutable collection type "
                            + cls.getName() + "; use immutable List.of/Set.of/Map.of instead");
        }

        if (visited.put(value, Boolean.TRUE) != null) {
            return;
        }

        if (cls.isRecord()) {
            for (RecordComponent rc : cls.getRecordComponents()) {
                String childPath = path.isEmpty() ? rc.getName() : path + "." + rc.getName();
                if (rc.getType().isArray()) {
                    throw new IllegalStateException(
                            "Workflow state component '" + childPath + "' has array type ("
                                    + rc.getType().getComponentType().getSimpleName()
                                    + "[]), which breaks value equality in Java records");
                }
                try {
                    Method accessor = rc.getAccessor();
                    accessor.setAccessible(true);
                    Object compVal = accessor.invoke(value);
                    validateImmutableRecursive(compVal, childPath, visited);
                } catch (ReflectiveOperationException e) {
                    throw new IllegalStateException("Failed to inspect record component '" + childPath + "'", e);
                }
            }
        } else if (value instanceof Collection<?> col) {
            int idx = 0;
            for (Object elem : col) {
                validateImmutableRecursive(elem, location + "[" + idx + "]", visited);
                idx++;
            }
        } else if (value instanceof Map<?, ?> map) {
            for (Map.Entry<?, ?> entry : map.entrySet()) {
                validateImmutableRecursive(entry.getKey(), location + ".key", visited);
                validateImmutableRecursive(entry.getValue(), location + "[" + entry.getKey() + "]", visited);
            }
        }
    }

    private static boolean isMutableCollectionOrMap(Class<?> cls) {
        if (MUTABLE_COLLECTION_TYPES.contains(cls)) {
            return true;
        }
        return EnumSet.class.isAssignableFrom(cls);
    }

    // -------------------------------------------------------------------------
    // Reflection Discovery & Canonical Sorting (ADV-CORE-08)
    // -------------------------------------------------------------------------

    private static String resolveWorkflowName(Class<?> specClass) {
        VerifiedWorkflow ann = specClass.getAnnotation(VerifiedWorkflow.class);
        if (ann != null && !ann.name().isBlank()) {
            return ann.name();
        }
        return specClass.getSimpleName();
    }

    private static List<Method> collectCanonicalMethods(Class<?> specClass) {
        Map<String, Method> uniqueBySig = new LinkedHashMap<>();
        Class<?> current = specClass;
        while (current != null && current != Object.class) {
            Method[] declared = current.getDeclaredMethods();
            Arrays.sort(declared, methodSignatureComparator());
            for (Method m : declared) {
                if (m.isSynthetic() || m.isBridge()) {
                    continue;
                }
                String sig = methodSignatureKey(m);
                uniqueBySig.putIfAbsent(sig, m);
            }
            current = current.getSuperclass();
        }
        List<Method> sorted = new ArrayList<>(uniqueBySig.values());
        sorted.sort(methodSignatureComparator());
        for (Method m : sorted) {
            m.setAccessible(true);
        }
        return sorted;
    }

    private static Comparator<Method> methodSignatureComparator() {
        return Comparator.comparing(Method::getName)
                .thenComparing(JavaModelChecker::paramTypesKey)
                .thenComparing(m -> m.getReturnType().getName());
    }

    private static String methodSignatureKey(Method m) {
        return m.getName() + "(" + paramTypesKey(m) + ")";
    }

    private static String paramTypesKey(Method m) {
        return Arrays.stream(m.getParameterTypes())
                .map(Class::getName)
                .collect(Collectors.joining(","));
    }

    private static Method findSingleInitialStateMethod(Class<?> specClass, List<Method> methods) {
        List<Method> found = methods.stream()
                .filter(m -> m.isAnnotationPresent(InitialState.class))
                .toList();
        if (found.isEmpty()) {
            throw new IllegalStateException(
                    "No @InitialState method declared on " + specClass.getName());
        }
        if (found.size() > 1) {
            throw new IllegalStateException(
                    "Multiple @InitialState methods declared on " + specClass.getName());
        }
        Method m = found.get(0);
        if (m.getParameterCount() != 0) {
            throw new IllegalStateException(
                    "@InitialState method '" + m.getName() + "' must take 0 parameters");
        }
        return m;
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

            Fairness effectiveFairness;
            if (ann.fairness() != Fairness.NONE) {
                effectiveFairness = ann.fairness();
            } else if (ann.fair()) {
                effectiveFairness = Fairness.WEAK;
            } else {
                effectiveFairness = Fairness.NONE;
            }

            String fairGroup = null;
            if (effectiveFairness != Fairness.NONE) {
                fairGroup = ann.fairGroup().isBlank() ? actionName : ann.fairGroup();
            }

            List<List<Object>> tuples = DomainEnumerator.enumerate(m);
            actions.add(new ActionMeta(actionName, m, ann.idempotent(), effectiveFairness, fairGroup, tuples));
        }
        actions.sort(Comparator.comparing((ActionMeta a) -> a.name)
                .thenComparing(a -> a.method.getName())
                .thenComparing(a -> paramTypesKey(a.method)));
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

    private static List<StepInvariantMeta> parseStepInvariants(List<Method> methods, Class<?> stateClass) {
        List<StepInvariantMeta> result = new ArrayList<>();
        for (Method m : methods) {
            StepInvariant ann = m.getAnnotation(StepInvariant.class);
            if (ann == null) {
                continue;
            }
            Class<?> ret = m.getReturnType();
            if (ret != boolean.class && ret != Boolean.class) {
                throw new IllegalArgumentException(
                        "@StepInvariant method '" + m.getName() + "' must return boolean");
            }
            Class<?>[] params = m.getParameterTypes();
            boolean takesActionName;
            if (params.length == 2
                    && params[0].isAssignableFrom(stateClass)
                    && params[1].isAssignableFrom(stateClass)) {
                takesActionName = false;
            } else if (params.length == 3
                    && params[0].isAssignableFrom(stateClass)
                    && String.class.equals(params[1])
                    && params[2].isAssignableFrom(stateClass)) {
                takesActionName = true;
            } else {
                throw new IllegalArgumentException(
                        "@StepInvariant method '" + m.getName() + "' must accept ("
                                + stateClass.getSimpleName() + ", " + stateClass.getSimpleName()
                                + ") or (" + stateClass.getSimpleName() + ", String, "
                                + stateClass.getSimpleName() + ")");
            }
            String name = ann.value().isBlank() ? m.getName() : ann.value();
            result.add(new StepInvariantMeta(name, m, takesActionName, ann.includeStuttering()));
        }
        result.sort(Comparator.comparing((StepInvariantMeta s) -> s.name)
                .thenComparing(s -> s.method.getName()));
        return result;
    }

    private static List<NamedMethod> parseStatePredicates(
            List<Method> methods,
            Class<? extends java.lang.annotation.Annotation> annClass,
            Class<?> stateClass) {
        List<NamedMethod> result = new ArrayList<>();
        for (Method m : methods) {
            if (!m.isAnnotationPresent(annClass)) {
                continue;
            }
            validateBooleanStatePredicateSignature(m, annClass.getSimpleName(), stateClass);
            String name;
            if (annClass == Invariant.class) {
                String v = m.getAnnotation(Invariant.class).value();
                name = v.isBlank() ? m.getName() : v;
            } else if (annClass == Absorbing.class) {
                String v = m.getAnnotation(Absorbing.class).value();
                name = v.isBlank() ? m.getName() : v;
            } else if (annClass == Eventually.class) {
                String v = m.getAnnotation(Eventually.class).value();
                name = v.isBlank() ? m.getName() : v;
            } else if (annClass == AlwaysEventually.class) {
                String v = m.getAnnotation(AlwaysEventually.class).value();
                name = v.isBlank() ? m.getName() : v;
            } else if (annClass == EventuallyAlways.class) {
                String v = m.getAnnotation(EventuallyAlways.class).value();
                name = v.isBlank() ? m.getName() : v;
            } else {
                name = m.getName();
            }
            result.add(new NamedMethod(name, m));
        }
        result.sort(Comparator.comparing((NamedMethod nm) -> nm.name)
                .thenComparing(nm -> nm.method.getName()));
        return result;
    }

    private static Map<String, Method> parseUniqueStatePredicates(List<Method> methods, Class<?> stateClass) {
        Map<String, Method> map = new LinkedHashMap<>();
        for (Method m : methods) {
            StatePredicate ann = m.getAnnotation(StatePredicate.class);
            if (ann == null) {
                continue;
            }
            validateBooleanStatePredicateSignature(m, "StatePredicate", stateClass);
            String name = ann.value();
            if (name == null || name.isBlank()) {
                throw new IllegalArgumentException(
                        "@StatePredicate on method '" + m.getName() + "' must have a non-blank name");
            }
            if (map.containsKey(name)) {
                throw new IllegalArgumentException(
                        "Duplicate @StatePredicate name '" + name + "' on method '" + m.getName() + "'");
            }
            map.put(name, m);
        }
        return map;
    }

    private static List<LeadsToMeta> parseLeadsTos(Class<?> specClass, Map<String, Method> statePredicates) {
        LeadsTo[] annotations = specClass.getAnnotationsByType(LeadsTo.class);
        List<LeadsToMeta> result = new ArrayList<>(annotations.length);
        for (LeadsTo lt : annotations) {
            Method fromMethod = statePredicates.get(lt.from());
            if (fromMethod == null) {
                throw new IllegalArgumentException(
                        "@LeadsTo references unknown 'from' @StatePredicate: '" + lt.from() + "'");
            }
            Method toMethod = statePredicates.get(lt.to());
            if (toMethod == null) {
                throw new IllegalArgumentException(
                        "@LeadsTo references unknown 'to' @StatePredicate: '" + lt.to() + "'");
            }
            String propName = lt.description().isBlank() ? (lt.from() + " ~> " + lt.to()) : lt.description();
            result.add(new LeadsToMeta(propName, fromMethod, toMethod));
        }
        return result;
    }

    private static List<GoalMeta> parseGoals(List<Method> methods, Class<?> stateClass) {
        List<GoalMeta> goals = new ArrayList<>();
        Set<String> seenNames = new HashSet<>();
        for (Method m : methods) {
            Goal ann = m.getAnnotation(Goal.class);
            if (ann == null) {
                continue;
            }
            String name = ann.value().isBlank() ? m.getName() : ann.value();
            if (!seenNames.add(name)) {
                throw new IllegalArgumentException(
                        "Duplicate @Goal name '" + name + "' on method '" + m.getName() + "'");
            }
            Class<?> ret = m.getReturnType();
            if (ret != boolean.class && ret != Boolean.class) {
                throw new IllegalArgumentException(
                        "@Goal method '" + m.getName() + "' must return boolean");
            }
            if (m.getParameterCount() != 1) {
                throw new IllegalArgumentException(
                        "@Goal method '" + m.getName() + "' must accept exactly 1 parameter ("
                                + stateClass.getSimpleName() + " or ExecutionTrace), got " + m.getParameterCount());
            }
            Class<?> p0 = m.getParameterTypes()[0];
            boolean isTraceGoal;
            if (ExecutionTrace.class.equals(p0)) {
                isTraceGoal = true;
            } else if (p0.isAssignableFrom(stateClass) && p0 != Object.class) {
                isTraceGoal = false;
            } else {
                throw new IllegalArgumentException(
                        "@Goal method '" + m.getName() + "' has invalid parameter type " + p0.getName()
                                + " (expected " + stateClass.getSimpleName() + " or ExecutionTrace)");
            }
            goals.add(new GoalMeta(name, m, isTraceGoal));
        }
        goals.sort(Comparator.comparing((GoalMeta g) -> g.name).thenComparing(g -> g.method.getName()));
        return goals;
    }

    private static void validateBooleanStatePredicateSignature(Method m, String annName, Class<?> stateClass) {
        Class<?> ret = m.getReturnType();
        if (ret != boolean.class && ret != Boolean.class) {
            throw new IllegalArgumentException(
                    "@" + annName + " method '" + m.getName() + "' must return boolean");
        }
        if (m.getParameterCount() != 1 || !m.getParameterTypes()[0].isAssignableFrom(stateClass)) {
            throw new IllegalArgumentException(
                    "@" + annName + " method '" + m.getName() + "' must accept single parameter of type "
                            + stateClass.getSimpleName());
        }
    }

    // -------------------------------------------------------------------------
    // Evaluation & Trace Helpers
    // -------------------------------------------------------------------------

    private static <S> void checkInvariants(
            Object specInstance,
            List<NamedMethod> invariants,
            S state,
            ExecutionTrace<S> trace,
            List<Violation> violations,
            Set<String> recordedKeys) {
        for (NamedMethod inv : invariants) {
            try {
                boolean holds = invokeBooleanPredicate(specInstance, inv.method, state);
                if (!holds) {
                    recordOnce(
                            violations,
                            recordedKeys,
                            Violation.Kind.INVARIANT,
                            inv.name,
                            "Invariant '" + inv.name + "' failed on state " + state,
                            trace,
                            List.of());
                }
            } catch (RuntimeException ex) {
                recordOnce(
                        violations,
                        recordedKeys,
                        Violation.Kind.INVARIANT,
                        inv.name,
                        "Invariant '" + inv.name + "' threw exception on state " + state + ": " + ex.getMessage(),
                        trace,
                        List.of());
            }
        }
    }

    private static <S> List<String> evaluateAbsorbings(
            Object specInstance,
            List<NamedMethod> absorbings,
            S state) {
        if (absorbings.isEmpty()) {
            return List.of();
        }
        List<String> matching = new ArrayList<>();
        for (NamedMethod abs : absorbings) {
            if (invokeBooleanPredicate(specInstance, abs.method, state)) {
                matching.add(abs.name);
            }
        }
        return matching;
    }

    private static <S> void checkGoals(
            Object specInstance,
            List<GoalMeta> goals,
            S state,
            ExecutionTrace<S> trace,
            Map<String, ExecutionTrace<S>> goalTraces) {
        for (GoalMeta goal : goals) {
            if (goalTraces.containsKey(goal.name)) {
                continue;
            }
            boolean satisfied = goal.takesTrace
                    ? invokeBooleanPredicate(specInstance, goal.method, trace)
                    : invokeBooleanPredicate(specInstance, goal.method, state);
            if (satisfied) {
                goalTraces.put(goal.name, trace);
            }
        }
    }

    private static <S> boolean hasUnmetTraceGoal(
            List<GoalMeta> goals,
            Map<String, ExecutionTrace<S>> goalTraces) {
        for (GoalMeta goal : goals) {
            if (goal.takesTrace && !goalTraces.containsKey(goal.name)) {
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
            if (!goal.takesTrace || goalTraces.containsKey(goal.name)) {
                continue;
            }
            if (invokeBooleanPredicate(specInstance, goal.method, trace)) {
                goalTraces.put(goal.name, trace);
            }
        }
    }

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

    @SuppressWarnings("unchecked")
    private static <S> StepResult<S, ?> invokeAction(
            Object specInstance,
            Method method,
            S state,
            List<Object> args) {
        Object[] callArgs = new Object[args.size() + 1];
        callArgs[0] = state;
        for (int i = 0; i < args.size(); i++) {
            callArgs[i + 1] = args.get(i);
        }
        return (StepResult<S, ?>) invokeMethod(specInstance, method, callArgs);
    }

    private static boolean invokeBooleanPredicate(Object specInstance, Method method, Object arg) {
        Object res = invokeMethod(specInstance, method, arg);
        if (!(res instanceof Boolean b)) {
            throw new IllegalStateException(
                    "Predicate method '" + method.getName() + "' returned non-boolean value: " + res);
        }
        return b;
    }

    private static Object invokeMethod(Object target, Method method, Object... args) {
        try {
            return method.invoke(target, args);
        } catch (InvocationTargetException e) {
            Throwable cause = e.getCause();
            if (cause instanceof RuntimeException re) {
                throw re;
            }
            if (cause instanceof Error err) {
                throw err;
            }
            throw new IllegalStateException(
                    "Method '" + method.getName() + "' threw checked exception: " + cause.getMessage(), cause);
        } catch (IllegalAccessException e) {
            throw new IllegalStateException("Cannot invoke method '" + method.getName() + "'", e);
        }
    }

    private record ActionMeta(
            String name,
            Method method,
            boolean idempotent,
            Fairness fairness,
            String fairGroup,
            List<List<Object>> domainTuples) {}

    private record StepInvariantMeta(
            String name,
            Method method,
            boolean takesActionName,
            boolean includeStuttering) {}

    private record StepInvariantFailure(String propertyName, String message) {}

    private record IdempotenceFailure<S>(String reason, TraceStep<S> secondStep) {}

    private record EvaluatedTransition<S>(
            ActionMeta action,
            List<Object> args,
            S rawNext,
            S targetState,
            List<? extends Effect> effects,
            String note,
            List<StepInvariantFailure> stepInvariantFailures,
            boolean brokeAbsorbing,
            IdempotenceFailure<S> idempotenceFailure) {}

    private record NodeExpansion<S>(
            int uId,
            S uState,
            List<String> matchingAbsorbings,
            List<EvaluatedTransition<S>> transitions) {}

    private record NamedMethod(String name, Method method) {}

    private record LeadsToMeta(String propertyName, Method fromMethod, Method toMethod) {}

    private record GoalMeta(String name, Method method, boolean takesTrace) {}
}
