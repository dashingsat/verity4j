package io.verifiedworkflow.core.property;

import io.verifiedworkflow.core.annotation.Absorbing;
import io.verifiedworkflow.core.annotation.Action;
import io.verifiedworkflow.core.annotation.Arbitrary;
import io.verifiedworkflow.core.annotation.Domain;
import io.verifiedworkflow.core.annotation.InitialState;
import io.verifiedworkflow.core.annotation.Invariant;
import io.verifiedworkflow.core.annotation.Range;
import io.verifiedworkflow.core.annotation.StepInvariant;
import io.verifiedworkflow.core.annotation.VerifiedWorkflow;
import io.verifiedworkflow.core.effect.Effect;
import io.verifiedworkflow.core.effect.StepResult;
import io.verifiedworkflow.core.engine.ExecutionTrace;
import io.verifiedworkflow.core.engine.TraceStep;
import io.verifiedworkflow.core.engine.Violation;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Parameter;
import java.lang.reflect.RecordComponent;
import java.math.BigDecimal;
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
import java.util.Objects;
import java.util.PriorityQueue;
import java.util.Random;
import java.util.Set;
import java.util.Stack;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.Vector;
import java.util.WeakHashMap;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentSkipListMap;
import java.util.concurrent.ConcurrentSkipListSet;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CopyOnWriteArraySet;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/**
 * Tier-2 stateful property explorer for unbounded/large data domains driven by ChoiceTape,
 * with automatic counterexample shrinking and deterministic vw1_ replay tokens.
 */
public final class PropertyExplorer {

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

    private PropertyExplorer() {}

    public static <S> PropertyReport<S> explore(Object specInstance) {
        return explore(specInstance, PropertyOptions.defaults());
    }

    public static <S> PropertyReport<S> explore(Object specInstance, PropertyOptions options) {
        if (specInstance == null) {
            throw new IllegalArgumentException("specInstance must not be null");
        }
        if (options == null) {
            throw new IllegalArgumentException("options must not be null");
        }
        if (options.trials() <= 0) {
            throw new IllegalArgumentException("options.trials() must be > 0, got: " + options.trials());
        }
        if (options.maxStepsPerTrial() < 0) {
            throw new IllegalArgumentException(
                    "options.maxStepsPerTrial() must be >= 0, got: " + options.maxStepsPerTrial());
        }
        if (options.maxShrinkIterations() < 0) {
            throw new IllegalArgumentException(
                    "options.maxShrinkIterations() must be >= 0, got: " + options.maxShrinkIterations());
        }

        long startNanos = System.nanoTime();
        ParsedSpec<S> spec = parseSpec(specInstance);
        Random masterRng = new Random(options.seed());

        int trialsExecuted = 0;
        int totalStepsExecuted = 0;
        int tapeBudgetPerTrial = Math.max(4096, options.maxStepsPerTrial() * 128 + 1024);

        for (int trial = 0; trial < options.trials(); trial++) {
            trialsExecuted++;
            Random trialRng = new Random(masterRng.nextLong());
            ChoiceTape tape = ChoiceTape.random(trialRng, tapeBudgetPerTrial);
            TrialResult<S> result = runSingleTrial(spec, tape, options.maxStepsPerTrial(), false);
            totalStepsExecuted += result.executedSteps;

            if (result.violation != null) {
                int originalFailingSteps = failingStepCount(result);
                TrialResult<S> finalResult = result;
                if (options.shrinkOnFailure() && options.maxShrinkIterations() > 0) {
                    finalResult = shrinkFailure(spec, result, options.maxShrinkIterations());
                }
                int shrunkFailingSteps = failingStepCount(finalResult);
                String replayToken = ChoiceTape.encodeChoices(finalResult.consumedChoices);
                long elapsedMs = elapsedMillis(startNanos);
                return new PropertyReport<>(
                        spec.workflowName,
                        false,
                        trialsExecuted,
                        totalStepsExecuted,
                        finalResult.violation,
                        replayToken,
                        originalFailingSteps,
                        shrunkFailingSteps,
                        elapsedMs);
            }
        }

        long elapsedMs = elapsedMillis(startNanos);
        return new PropertyReport<>(
                spec.workflowName,
                true,
                trialsExecuted,
                totalStepsExecuted,
                null,
                null,
                0,
                0,
                elapsedMs);
    }

    public static <S> PropertyReport<S> replay(Object specInstance, String replayToken) {
        if (specInstance == null) {
            throw new IllegalArgumentException("specInstance must not be null");
        }
        ChoiceTape tape = ChoiceTape.decodeToken(replayToken);
        long startNanos = System.nanoTime();
        ParsedSpec<S> spec = parseSpec(specInstance);
        TrialResult<S> result = runSingleTrial(spec, tape, Integer.MAX_VALUE, true);
        long elapsedMs = elapsedMillis(startNanos);

        if (result.violation != null) {
            int failingSteps = failingStepCount(result);
            return new PropertyReport<>(
                    spec.workflowName,
                    false,
                    1,
                    result.executedSteps,
                    result.violation,
                    ChoiceTape.encodeChoices(result.consumedChoices),
                    failingSteps,
                    failingSteps,
                    elapsedMs);
        }

        return new PropertyReport<>(
                spec.workflowName,
                true,
                1,
                result.executedSteps,
                null,
                null,
                0,
                0,
                elapsedMs);
    }

    // -------------------------------------------------------------------------
    // Single Trial Execution
    // -------------------------------------------------------------------------

    private static <S> TrialResult<S> runSingleTrial(
            ParsedSpec<S> spec,
            ChoiceTape tape,
            int maxSteps,
            boolean replayMode) {
        S initialState;
        try {
            if (spec.initialStates.size() == 1) {
                initialState = spec.initialStates.get(0);
            } else {
                initialState = tape.chooseFrom(spec.initialStates);
            }
        } catch (ChoiceTape.TapeExhaustedException e) {
            return new TrialResult<>(0, 0, List.of(), tape.consumedChoices(), null);
        }

        int initChoiceEnd = tape.choicesConsumed();
        List<TraceStep<S>> traceSteps = new ArrayList<>();
        List<ChoiceSlice> stepSlices = new ArrayList<>();

        // Step 0 @Invariant check
        Violation initViolation = checkInvariants(
                spec.specInstance, spec.invariants, initialState, initialState, traceSteps);
        if (initViolation != null) {
            return new TrialResult<>(0, initChoiceEnd, List.of(), tape.consumedChoices(), initViolation);
        }

        if (spec.actions.isEmpty() || maxSteps == 0) {
            return new TrialResult<>(0, initChoiceEnd, List.of(), tape.consumedChoices(), null);
        }

        S current = initialState;
        int executedSteps = 0;
        int attempts = 0;
        int consecutiveDisabled = 0;
        int maxAttempts = replayMode
                ? Integer.MAX_VALUE
                : Math.max(maxSteps * 4, maxSteps + 16);
        int maxConsecutiveDisabled = Math.max(spec.actions.size() * 4, 32);

        while (executedSteps < maxSteps && attempts < maxAttempts) {
            if (!replayMode && consecutiveDisabled >= maxConsecutiveDisabled) {
                break;
            }
            attempts++;

            int sliceStart = tape.choicesConsumed();
            ActionSpec action;
            List<Object> args;
            try {
                action = tape.chooseFrom(spec.actions);
                args = drawArguments(action, tape);
            } catch (ChoiceTape.TapeExhaustedException e) {
                break;
            }
            int sliceEnd = tape.choicesConsumed();
            stepSlices.add(new ChoiceSlice(sliceStart, sliceEnd));

            StepResult<S, ?> result = invokeAction(spec.specInstance, action.method, current, args);
            if (result == null || result.isDisabled()) {
                consecutiveDisabled++;
                continue;
            }
            consecutiveDisabled = 0;

            S nextState = result.nextState();
            if (nextState == null) {
                throw new IllegalStateException(
                        "Enabled @Action '" + action.name + "' returned null nextState from state " + current);
            }

            List<? extends Effect> effects =
                    result.effects() == null ? List.of() : List.copyOf(result.effects());
            String note = result.note() == null ? "" : result.note();
            TraceStep<S> step = new TraceStep<>(action.name, args, nextState, effects, note);
            traceSteps.add(step);
            executedSteps++;

            boolean isStuttering = nextState.equals(current);

            // 1. @StepInvariant check
            Violation stepInvViolation = checkStepInvariants(
                    spec.specInstance,
                    spec.stepInvariants,
                    initialState,
                    traceSteps,
                    current,
                    action.name,
                    nextState,
                    isStuttering);
            if (stepInvViolation != null) {
                return new TrialResult<>(
                        executedSteps, initChoiceEnd, List.copyOf(stepSlices), tape.consumedChoices(), stepInvViolation);
            }

            // 2. @Absorbing check
            if (!isStuttering && !spec.absorbings.isEmpty()) {
                Violation absorbingViolation = checkAbsorbings(
                        spec.specInstance,
                        spec.absorbings,
                        initialState,
                        traceSteps,
                        current,
                        action.name,
                        nextState);
                if (absorbingViolation != null) {
                    return new TrialResult<>(
                            executedSteps,
                            initChoiceEnd,
                            List.copyOf(stepSlices),
                            tape.consumedChoices(),
                            absorbingViolation);
                }
            }

            // 3. @Action(idempotent = true) check
            if (action.idempotent) {
                Violation idempViolation = checkIdempotence(
                        spec.specInstance, action, initialState, traceSteps, nextState, args);
                if (idempViolation != null) {
                    return new TrialResult<>(
                            executedSteps, initChoiceEnd, List.copyOf(stepSlices), tape.consumedChoices(), idempViolation);
                }
            }

            // 4. @Invariant check on nextState
            Violation invViolation = checkInvariants(
                    spec.specInstance, spec.invariants, initialState, nextState, traceSteps);
            if (invViolation != null) {
                return new TrialResult<>(
                        executedSteps, initChoiceEnd, List.copyOf(stepSlices), tape.consumedChoices(), invViolation);
            }

            current = nextState;
        }

        return new TrialResult<>(executedSteps, initChoiceEnd, List.copyOf(stepSlices), tape.consumedChoices(), null);
    }

    // -------------------------------------------------------------------------
    // Automatic Delta-Debugging Shrinking
    // -------------------------------------------------------------------------

    private static <S> TrialResult<S> shrinkFailure(
            ParsedSpec<S> spec,
            TrialResult<S> original,
            int maxShrinkIterations) {
        Violation.Kind targetKind = original.violation.kind();
        String targetProp = original.violation.propertyName();
        TrialResult<S> best = original;
        int[] budget = new int[] {maxShrinkIterations};

        // Pass 1: Step-slice deletion delta debugging (ddmin)
        best = shrinkSlicesDdmin(spec, best, targetKind, targetProp, budget);

        // Pass 2: Choice-value binary-search reduction toward 0
        for (int idx = 0; idx < best.consumedChoices.length && budget[0] > 0; idx++) {
            long currentVal = best.consumedChoices[idx];
            if (currentVal == 0L) {
                continue;
            }
            long[] zeroCand = best.consumedChoices.clone();
            zeroCand[idx] = 0L;
            TrialResult<S> zeroRes = tryShrinkCandidate(spec, zeroCand, targetKind, targetProp, best, budget);
            if (zeroRes != null) {
                best = zeroRes;
                continue;
            }

            long low = 0L;
            long high = currentVal;
            while (low + 1L < high && budget[0] > 0 && idx < best.consumedChoices.length) {
                long mid = low + ((high - low) >>> 1);
                long[] cand = best.consumedChoices.clone();
                cand[idx] = mid;
                TrialResult<S> midRes = tryShrinkCandidate(spec, cand, targetKind, targetProp, best, budget);
                if (midRes != null) {
                    best = midRes;
                    high = mid;
                } else {
                    low = mid;
                }
            }
        }

        // Pass 3: Final single-slice cleanup in case Pass 2 enabled further step deletion
        if (budget[0] > 0 && best.stepSlices.size() > 1) {
            best = shrinkSlicesDdmin(spec, best, targetKind, targetProp, budget);
        }

        return best;
    }

    private static <S> TrialResult<S> shrinkSlicesDdmin(
            ParsedSpec<S> spec,
            TrialResult<S> initialBest,
            Violation.Kind targetKind,
            String targetProp,
            int[] budget) {
        TrialResult<S> best = initialBest;
        if (best.stepSlices.isEmpty() || budget[0] <= 0) {
            return best;
        }

        int chunkSize = Math.max(1, best.stepSlices.size() / 2);
        while (budget[0] > 0 && !best.stepSlices.isEmpty()) {
            boolean improved = false;
            int n = best.stepSlices.size();
            for (int start = 0; start < n && budget[0] > 0; start += chunkSize) {
                int end = Math.min(start + chunkSize, n);
                long[] candidate = buildChoicesExcludingSlices(best, start, end);
                TrialResult<S> res = tryShrinkCandidate(spec, candidate, targetKind, targetProp, best, budget);
                if (res != null && isStrictlySmaller(res, best)) {
                    best = res;
                    improved = true;
                    int newN = best.stepSlices.size();
                    chunkSize = Math.min(chunkSize, Math.max(1, newN / 2));
                    break;
                }
            }
            if (!improved) {
                if (chunkSize == 1) {
                    break;
                }
                chunkSize = Math.max(1, chunkSize / 2);
            }
        }
        return best;
    }

    private static <S> TrialResult<S> tryShrinkCandidate(
            ParsedSpec<S> spec,
            long[] candidateChoices,
            Violation.Kind targetKind,
            String targetProp,
            TrialResult<S> currentBest,
            int[] budget) {
        if (budget[0] <= 0) {
            return null;
        }
        budget[0]--;
        TrialResult<S> res = runSingleTrial(spec, ChoiceTape.of(candidateChoices), Integer.MAX_VALUE, true);
        if (res.violation == null) {
            return null;
        }
        if (res.violation.kind() != targetKind || !Objects.equals(res.violation.propertyName(), targetProp)) {
            return null;
        }
        if (failingStepCount(res) > failingStepCount(currentBest)) {
            return null;
        }
        return res;
    }

    private static <S> boolean isStrictlySmaller(TrialResult<S> candidate, TrialResult<S> best) {
        int candSteps = failingStepCount(candidate);
        int bestSteps = failingStepCount(best);
        if (candSteps < bestSteps) {
            return true;
        }
        if (candSteps == bestSteps) {
            if (candidate.stepSlices.size() < best.stepSlices.size()) {
                return true;
            }
            return candidate.consumedChoices.length < best.consumedChoices.length;
        }
        return false;
    }

    private static <S> long[] buildChoicesExcludingSlices(
            TrialResult<S> best,
            int excludeStart,
            int excludeEnd) {
        int totalLen = best.initChoiceEnd;
        for (int i = 0; i < best.stepSlices.size(); i++) {
            if (i >= excludeStart && i < excludeEnd) {
                continue;
            }
            ChoiceSlice slice = best.stepSlices.get(i);
            totalLen += (slice.end - slice.start);
        }
        long[] result = new long[totalLen];
        int pos = 0;
        if (best.initChoiceEnd > 0) {
            System.arraycopy(best.consumedChoices, 0, result, 0, best.initChoiceEnd);
            pos = best.initChoiceEnd;
        }
        for (int i = 0; i < best.stepSlices.size(); i++) {
            if (i >= excludeStart && i < excludeEnd) {
                continue;
            }
            ChoiceSlice slice = best.stepSlices.get(i);
            int len = slice.end - slice.start;
            if (len > 0) {
                System.arraycopy(best.consumedChoices, slice.start, result, pos, len);
                pos += len;
            }
        }
        return result;
    }

    private static <S> int failingStepCount(TrialResult<S> result) {
        if (result.violation != null && result.violation.prefix() != null) {
            return result.violation.prefix().steps().size();
        }
        return result.executedSteps;
    }

    // -------------------------------------------------------------------------
    // Parameter Drawing from ChoiceTape
    // -------------------------------------------------------------------------

    private static List<Object> drawArguments(ActionSpec action, ChoiceTape tape) {
        if (action.params.isEmpty()) {
            return List.of();
        }
        List<Object> args = new ArrayList<>(action.params.size());
        for (ParamGenerator gen : action.params) {
            args.add(gen.draw(tape));
        }
        return List.copyOf(args);
    }

    private static ParamGenerator buildParamGenerator(String actionName, Parameter param, int index) {
        Class<?> type = param.getType();
        String desc = param.getName() + " (arg" + index + ", type " + type.getSimpleName() + ")";

        if (type.isEnum()) {
            Object[] constants = type.getEnumConstants();
            if (constants == null || constants.length == 0) {
                throw new IllegalArgumentException(
                        "Action '" + actionName + "' parameter " + desc + " has an empty enum domain");
            }
            List<Object> list = List.copyOf(Arrays.asList(constants));
            return tape -> tape.chooseFrom(list);
        }

        if (type == boolean.class || type == Boolean.class) {
            return ChoiceTape::chooseBoolean;
        }

        if (param.isAnnotationPresent(Range.class)) {
            if (type != int.class && type != Integer.class) {
                throw new IllegalArgumentException(
                        "Action '" + actionName + "' parameter " + desc
                                + " uses @Range on unsupported type " + type.getName());
            }
            Range range = param.getAnnotation(Range.class);
            if (range.min() > range.max()) {
                throw new IllegalArgumentException(
                        "Action '" + actionName + "' parameter " + desc
                                + " has invalid @Range(min=" + range.min() + ", max=" + range.max() + ")");
            }
            int min = range.min();
            int max = range.max();
            return tape -> tape.chooseInt(min, max);
        }

        if (param.isAnnotationPresent(Domain.class)) {
            if (type != String.class) {
                throw new IllegalArgumentException(
                        "Action '" + actionName + "' parameter " + desc
                                + " uses @Domain on unsupported type " + type.getName());
            }
            Domain domain = param.getAnnotation(Domain.class);
            String[] values = domain.value();
            if (values == null || values.length == 0) {
                throw new IllegalArgumentException(
                        "Action '" + actionName + "' parameter " + desc + " has empty @Domain({})");
            }
            List<String> list = List.copyOf(Arrays.asList(values));
            return tape -> tape.chooseFrom(list);
        }

        if (param.isAnnotationPresent(Arbitrary.class)) {
            Arbitrary arb = param.getAnnotation(Arbitrary.class);
            if (type == BigDecimal.class) {
                if (arb.min() > arb.max()) {
                    throw new IllegalArgumentException(
                            "Action '" + actionName + "' parameter " + desc
                                    + " has invalid @Arbitrary(min=" + arb.min() + ", max=" + arb.max() + ")");
                }
                long min = arb.min();
                long max = arb.max();
                int scale = arb.scale();
                return tape -> tape.chooseBigDecimal(min, max, scale);
            }
            if (type == String.class) {
                if (arb.maxLength() < 0) {
                    throw new IllegalArgumentException(
                            "Action '" + actionName + "' parameter " + desc
                                    + " has invalid @Arbitrary(maxLength=" + arb.maxLength() + ")");
                }
                int maxLen = arb.maxLength();
                return tape -> tape.chooseString(maxLen);
            }
            if (type == int.class || type == Integer.class) {
                if (arb.min() > arb.max()
                        || arb.min() < Integer.MIN_VALUE
                        || arb.max() > Integer.MAX_VALUE) {
                    throw new IllegalArgumentException(
                            "Action '" + actionName + "' parameter " + desc
                                    + " has invalid int @Arbitrary(min=" + arb.min() + ", max=" + arb.max() + ")");
                }
                int min = (int) arb.min();
                int max = (int) arb.max();
                return tape -> tape.chooseInt(min, max);
            }
            if (type == long.class || type == Long.class) {
                if (arb.min() > arb.max()) {
                    throw new IllegalArgumentException(
                            "Action '" + actionName + "' parameter " + desc
                                    + " has invalid long @Arbitrary(min=" + arb.min() + ", max=" + arb.max() + ")");
                }
                long min = arb.min();
                long max = arb.max();
                return tape -> tape.chooseLong(min, max);
            }
            throw new IllegalArgumentException(
                    "Action '" + actionName + "' parameter " + desc
                            + " uses @Arbitrary on unsupported type " + type.getName());
        }

        throw new IllegalArgumentException(
                "Action '" + actionName + "' parameter " + desc
                        + " is not supported by PropertyExplorer (expected Enum, boolean/Boolean,"
                        + " @Range int/Integer, @Domain String, or @Arbitrary BigDecimal/String/int/long)");
    }

    // -------------------------------------------------------------------------
    // Safety Property Checks
    // -------------------------------------------------------------------------

    private static <S> Violation checkInvariants(
            Object specInstance,
            List<NamedMethod> invariants,
            S initialState,
            S state,
            List<TraceStep<S>> steps) {
        for (NamedMethod inv : invariants) {
            try {
                if (!invokeBooleanPredicate(specInstance, inv.method, state)) {
                    ExecutionTrace<S> trace = new ExecutionTrace<>(initialState, List.copyOf(steps));
                    return new Violation(
                            Violation.Kind.INVARIANT,
                            inv.name,
                            "Invariant '" + inv.name + "' failed on state " + state,
                            trace,
                            List.of());
                }
            } catch (RuntimeException ex) {
                ExecutionTrace<S> trace = new ExecutionTrace<>(initialState, List.copyOf(steps));
                return new Violation(
                        Violation.Kind.INVARIANT,
                        inv.name,
                        "Invariant '" + inv.name + "' threw exception on state " + state + ": " + ex.getMessage(),
                        trace,
                        List.of());
            }
        }
        return null;
    }

    private static <S> Violation checkStepInvariants(
            Object specInstance,
            List<StepInvariantMeta> stepInvariants,
            S initialState,
            List<TraceStep<S>> steps,
            S prevState,
            String actionName,
            S nextState,
            boolean isStuttering) {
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
                    ExecutionTrace<S> trace = new ExecutionTrace<>(initialState, List.copyOf(steps));
                    return new Violation(
                            Violation.Kind.STEP_INVARIANT,
                            si.name,
                            "Step invariant '" + si.name + "' failed on transition " + prevState
                                    + " --[" + actionName + "]--> " + nextState,
                            trace,
                            List.of());
                }
            } catch (RuntimeException ex) {
                ExecutionTrace<S> trace = new ExecutionTrace<>(initialState, List.copyOf(steps));
                return new Violation(
                        Violation.Kind.STEP_INVARIANT,
                        si.name,
                        "Step invariant '" + si.name + "' threw exception on transition " + prevState
                                + " --[" + actionName + "]--> " + nextState + ": " + ex.getMessage(),
                        trace,
                        List.of());
            }
        }
        return null;
    }

    private static <S> Violation checkAbsorbings(
            Object specInstance,
            List<NamedMethod> absorbings,
            S initialState,
            List<TraceStep<S>> steps,
            S prevState,
            String actionName,
            S nextState) {
        for (NamedMethod abs : absorbings) {
            if (invokeBooleanPredicate(specInstance, abs.method, prevState)) {
                ExecutionTrace<S> trace = new ExecutionTrace<>(initialState, List.copyOf(steps));
                return new Violation(
                        Violation.Kind.ABSORBING,
                        abs.name,
                        "Absorbing state " + prevState + " satisfying @" + abs.name
                                + " mutated to " + nextState + " via action '" + actionName + "'",
                        trace,
                        List.of());
            }
        }
        return null;
    }

    private static <S> Violation checkIdempotence(
            Object specInstance,
            ActionSpec action,
            S initialState,
            List<TraceStep<S>> steps,
            S nextState,
            List<Object> args) {
        StepResult<S, ?> second = invokeAction(specInstance, action.method, nextState, args);
        boolean becameDisabled = (second == null || second.isDisabled());
        if (!becameDisabled && second.nextState() == null) {
            throw new IllegalStateException(
                    "Enabled @Action '" + action.name
                            + "' returned null nextState on second (idempotence) invocation from " + nextState);
        }
        if (becameDisabled || !second.nextState().equals(nextState)) {
            TraceStep<S> secondStep = becameDisabled
                    ? new TraceStep<>(action.name, args, nextState, List.of(), "disabled on second invocation")
                    : new TraceStep<>(
                            action.name,
                            args,
                            second.nextState(),
                            second.effects() == null ? List.of() : List.copyOf(second.effects()),
                            second.note() == null ? "" : second.note());
            List<TraceStep<S>> stepsWithBoth = new ArrayList<>(steps.size() + 1);
            stepsWithBoth.addAll(steps);
            stepsWithBoth.add(secondStep);
            ExecutionTrace<S> idempTrace = new ExecutionTrace<>(initialState, List.copyOf(stepsWithBoth));
            String reason = becameDisabled
                    ? "Action '" + action.name + "' became disabled on second invocation from " + nextState
                    : "Action '" + action.name + "' changed state on second invocation: "
                            + nextState + " -> " + second.nextState();
            return new Violation(
                    Violation.Kind.IDEMPOTENCE,
                    action.name,
                    reason,
                    idempTrace,
                    List.of());
        }
        return null;
    }

    // -------------------------------------------------------------------------
    // Reflection Discovery & Preflight Validation
    // -------------------------------------------------------------------------

    @SuppressWarnings("unchecked")
    private static <S> ParsedSpec<S> parseSpec(Object specInstance) {
        Class<?> specClass = specInstance.getClass();
        String workflowName = resolveWorkflowName(specClass);
        List<Method> allMethods = collectCanonicalMethods(specClass);

        Method initMethod = findSingleInitialStateMethod(specClass, allMethods);
        List<S> rawInitialStates = resolveInitialStates(specInstance, initMethod);
        Class<S> stateClass = (Class<S>) rawInitialStates.get(0).getClass();

        // Deduplicate & sort canonically
        List<S> sortedInits = new ArrayList<>(rawInitialStates);
        sortedInits.sort(Comparator.comparing(PropertyExplorer::canonicalKey));
        List<S> initialStates = List.copyOf(new LinkedHashSet<>(sortedInits));

        List<ActionSpec> actions = parseActions(allMethods, stateClass);
        List<NamedMethod> invariants = parseStatePredicates(allMethods, Invariant.class, stateClass);
        List<StepInvariantMeta> stepInvariants = parseStepInvariants(allMethods, stateClass);
        List<NamedMethod> absorbings = parseStatePredicates(allMethods, Absorbing.class, stateClass);

        return new ParsedSpec<>(specInstance, workflowName, initialStates, actions, invariants, stepInvariants, absorbings);
    }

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
                String sig = m.getName() + "(" + paramTypesKey(m) + ")";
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
                .thenComparing(PropertyExplorer::paramTypesKey)
                .thenComparing(m -> m.getReturnType().getName());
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
            throw new IllegalStateException("No @InitialState method declared on " + specClass.getName());
        }
        if (found.size() > 1) {
            throw new IllegalStateException("Multiple @InitialState methods declared on " + specClass.getName());
        }
        Method m = found.get(0);
        if (m.getParameterCount() != 0) {
            throw new IllegalStateException("@InitialState method '" + m.getName() + "' must take 0 parameters");
        }
        return m;
    }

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
                            + cls.getComponentType().getSimpleName() + "[])");
        }
        if (MUTABLE_COLLECTION_TYPES.contains(cls) || EnumSet.class.isAssignableFrom(cls)) {
            throw new IllegalStateException(
                    "Workflow state component '" + location + "' contains mutable collection type " + cls.getName());
        }
        if (visited.put(value, Boolean.TRUE) != null) {
            return;
        }
        if (cls.isRecord()) {
            for (RecordComponent rc : cls.getRecordComponents()) {
                String childPath = path.isEmpty() ? rc.getName() : path + "." + rc.getName();
                if (rc.getType().isArray()) {
                    throw new IllegalStateException(
                            "Workflow state component '" + childPath + "' has array type");
                }
                try {
                    Method accessor = rc.getAccessor();
                    accessor.setAccessible(true);
                    validateImmutableRecursive(accessor.invoke(value), childPath, visited);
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

    private static List<ActionSpec> parseActions(List<Method> methods, Class<?> stateClass) {
        List<ActionSpec> actions = new ArrayList<>();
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
            Parameter[] params = m.getParameters();
            List<ParamGenerator> generators = new ArrayList<>(Math.max(0, params.length - 1));
            for (int i = 1; i < params.length; i++) {
                generators.add(buildParamGenerator(actionName, params[i], i));
            }
            actions.add(new ActionSpec(actionName, m, ann.idempotent(), List.copyOf(generators)));
        }
        actions.sort(Comparator.comparing((ActionSpec a) -> a.name)
                .thenComparing(a -> a.method.getName())
                .thenComparing(a -> paramTypesKey(a.method)));
        return List.copyOf(actions);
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
            Class<?> ret = m.getReturnType();
            if (ret != boolean.class && ret != Boolean.class) {
                throw new IllegalArgumentException(
                        "@" + annClass.getSimpleName() + " method '" + m.getName() + "' must return boolean");
            }
            if (m.getParameterCount() != 1 || !m.getParameterTypes()[0].isAssignableFrom(stateClass)) {
                throw new IllegalArgumentException(
                        "@" + annClass.getSimpleName() + " method '" + m.getName()
                                + "' must accept single parameter of type " + stateClass.getSimpleName());
            }
            String name;
            if (annClass == Invariant.class) {
                String v = m.getAnnotation(Invariant.class).value();
                name = v.isBlank() ? m.getName() : v;
            } else if (annClass == Absorbing.class) {
                String v = m.getAnnotation(Absorbing.class).value();
                name = v.isBlank() ? m.getName() : v;
            } else {
                name = m.getName();
            }
            result.add(new NamedMethod(name, m));
        }
        result.sort(Comparator.comparing((NamedMethod nm) -> nm.name)
                .thenComparing(nm -> nm.method.getName()));
        return List.copyOf(result);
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
        return List.copyOf(result);
    }

    private static String canonicalKey(Object value) {
        if (value == null) {
            return "NULL";
        }
        if (value instanceof Enum<?> e) {
            return e.getDeclaringClass().getName() + "#" + e.name();
        }
        if (value instanceof Set<?> set) {
            List<String> elems = new ArrayList<>(set.size());
            for (Object o : set) {
                elems.add(canonicalKey(o));
            }
            Collections.sort(elems);
            return "SET(" + String.join(",", elems) + ")";
        }
        if (value instanceof Map<?, ?> map) {
            List<String> entries = new ArrayList<>(map.size());
            for (Map.Entry<?, ?> e : map.entrySet()) {
                entries.add(canonicalKey(e.getKey()) + "=" + canonicalKey(e.getValue()));
            }
            Collections.sort(entries);
            return "MAP(" + String.join(",", entries) + ")";
        }
        if (value instanceof List<?> list) {
            List<String> elems = new ArrayList<>(list.size());
            for (Object o : list) {
                elems.add(canonicalKey(o));
            }
            return "LIST(" + String.join(",", elems) + ")";
        }
        if (value.getClass().isRecord()) {
            RecordComponent[] rcs = value.getClass().getRecordComponents();
            StringBuilder sb = new StringBuilder(value.getClass().getName()).append('(');
            for (int i = 0; i < rcs.length; i++) {
                if (i > 0) {
                    sb.append(',');
                }
                try {
                    Method acc = rcs[i].getAccessor();
                    acc.setAccessible(true);
                    sb.append(rcs[i].getName()).append('=').append(canonicalKey(acc.invoke(value)));
                } catch (ReflectiveOperationException e) {
                    sb.append(rcs[i].getName()).append("=?");
                }
            }
            return sb.append(')').toString();
        }
        return value.getClass().getName() + ":" + value;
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

    private static long elapsedMillis(long startNanos) {
        return Math.max(0L, (System.nanoTime() - startNanos) / 1_000_000L);
    }

    @FunctionalInterface
    private interface ParamGenerator {
        Object draw(ChoiceTape tape);
    }

    private record ActionSpec(String name, Method method, boolean idempotent, List<ParamGenerator> params) {}

    private record NamedMethod(String name, Method method) {}

    private record StepInvariantMeta(
            String name,
            Method method,
            boolean takesActionName,
            boolean includeStuttering) {}

    private record ParsedSpec<S>(
            Object specInstance,
            String workflowName,
            List<S> initialStates,
            List<ActionSpec> actions,
            List<NamedMethod> invariants,
            List<StepInvariantMeta> stepInvariants,
            List<NamedMethod> absorbings) {}

    private record ChoiceSlice(int start, int end) {}

    private record TrialResult<S>(
            int executedSteps,
            int initChoiceEnd,
            List<ChoiceSlice> stepSlices,
            long[] consumedChoices,
            Violation violation) {}
}
