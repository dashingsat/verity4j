package io.verity4j.core.property;

import io.verity4j.core.annotation.Absorbing;
import io.verity4j.core.annotation.Action;
import io.verity4j.core.annotation.Arbitrary;
import io.verity4j.core.annotation.Domain;
import io.verity4j.core.annotation.Invariant;
import io.verity4j.core.annotation.Range;
import io.verity4j.core.effect.Effect;
import io.verity4j.core.effect.StepResult;
import io.verity4j.core.engine.ExecutionTrace;
import io.verity4j.core.engine.TraceStep;
import io.verity4j.core.engine.Violation;
import io.verity4j.core.internal.CanonicalSerializer;
import io.verity4j.core.internal.SafetyEvaluator;
import io.verity4j.core.internal.SafetyEvaluator.IdempotenceFailure;
import io.verity4j.core.internal.SafetyEvaluator.PropertyFailure;
import io.verity4j.core.internal.SpecReflection;
import io.verity4j.core.internal.SpecReflection.MethodInvoker;
import io.verity4j.core.internal.SpecReflection.NamedMethod;
import io.verity4j.core.internal.SpecReflection.StepInvariantMeta;
import io.verity4j.core.internal.StateImmutabilityValidator;
import io.verity4j.core.property.TraceShrinker.ChoiceSlice;
import io.verity4j.core.property.TraceShrinker.TrialResult;
import java.lang.reflect.Method;
import java.lang.reflect.Parameter;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;

/**
 * Tier-2 stateful property explorer for unbounded/large data domains driven by {@link ChoiceTape},
 * with automatic counterexample shrinking via {@link TraceShrinker} and deterministic {@code v4j1_}
 * replay tokens.
 */
public final class PropertyExplorer {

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
        ParsedSpec<S> spec = parseSpec(specInstance, options.allowedValueTypes(), options.customGenerators());
        Random masterRng = new Random(options.seed());

        int trialsExecuted = 0;
        int totalStepsExecuted = 0;
        int tapeBudgetPerTrial = Math.max(4096, options.maxStepsPerTrial() * 128 + 1024);

        for (int trial = 0; trial < options.trials(); trial++) {
            trialsExecuted++;
            Random trialRng = new Random(masterRng.nextLong());
            ChoiceTape tape = ChoiceTape.random(trialRng, tapeBudgetPerTrial);
            TrialResult<S> result = runSingleTrial(spec, tape, options.maxStepsPerTrial(), false);
            totalStepsExecuted += result.executedSteps();

            if (result.violation() != null) {
                int originalFailingSteps = TraceShrinker.failingStepCount(result);
                TrialResult<S> finalResult = result;
                if (options.shrinkOnFailure() && options.maxShrinkIterations() > 0) {
                    finalResult = TraceShrinker.shrink(
                            result,
                            options.maxShrinkIterations(),
                            cand -> runSingleTrial(spec, ChoiceTape.of(cand), Integer.MAX_VALUE, true));
                }
                int shrunkFailingSteps = TraceShrinker.failingStepCount(finalResult);
                String replayToken = ChoiceTape.encodeChoices(finalResult.consumedChoices());
                long elapsedMs = elapsedMillis(startNanos);
                return new PropertyReport<>(
                        spec.workflowName,
                        false,
                        trialsExecuted,
                        totalStepsExecuted,
                        finalResult.violation(),
                        replayToken,
                        originalFailingSteps,
                        shrunkFailingSteps,
                        elapsedMs,
                        options.seed());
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
                elapsedMs,
                options.seed());
    }

    public static <S> PropertyReport<S> replay(Object specInstance, String replayToken) {
        return replay(specInstance, replayToken, PropertyOptions.defaults());
    }

    public static <S> PropertyReport<S> replay(
            Object specInstance, String replayToken, PropertyOptions options) {
        if (specInstance == null) {
            throw new IllegalArgumentException("specInstance must not be null");
        }
        if (options == null) {
            throw new IllegalArgumentException("options must not be null");
        }
        ChoiceTape tape = ChoiceTape.decodeToken(replayToken);
        long startNanos = System.nanoTime();
        ParsedSpec<S> spec = parseSpec(specInstance, options.allowedValueTypes(), options.customGenerators());
        TrialResult<S> result = runSingleTrial(spec, tape, Integer.MAX_VALUE, true);
        long elapsedMs = elapsedMillis(startNanos);

        if (result.violation() != null) {
            int failingSteps = TraceShrinker.failingStepCount(result);
            return new PropertyReport<>(
                    spec.workflowName,
                    false,
                    1,
                    result.executedSteps(),
                    result.violation(),
                    ChoiceTape.encodeChoices(result.consumedChoices()),
                    failingSteps,
                    failingSteps,
                    elapsedMs,
                    0L);
        }

        return new PropertyReport<>(
                spec.workflowName,
                true,
                1,
                result.executedSteps(),
                null,
                null,
                0,
                0,
                elapsedMs,
                0L);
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

            StepResult<S, ?> result = action.invoker.invokeAction(spec.specInstance, current, args);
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
            if (nextState != current) {
                StateImmutabilityValidator.validateStateRecord(nextState, spec.allowedValueTypes);
            }

            List<? extends Effect> effects =
                    result.effects() == null ? List.of() : List.copyOf(result.effects());
            String note = result.note() == null ? "" : result.note();
            TraceStep<S> step = new TraceStep<>(action.name, args, nextState, effects, note);
            traceSteps.add(step);
            executedSteps++;

            boolean isStuttering = nextState.equals(current);

            // 1. @StepInvariant check
            PropertyFailure stepFailure = SafetyEvaluator.evaluateFirstStepInvariantFailure(
                    spec.specInstance, spec.stepInvariants, current, action.name, nextState, isStuttering);
            if (stepFailure != null) {
                ExecutionTrace<S> trace = new ExecutionTrace<>(initialState, List.copyOf(traceSteps));
                Violation v = new Violation(
                        Violation.Kind.STEP_INVARIANT,
                        stepFailure.propertyName(),
                        stepFailure.message(),
                        trace,
                        List.of());
                return new TrialResult<>(
                        executedSteps, initChoiceEnd, List.copyOf(stepSlices), tape.consumedChoices(), v);
            }

            // 2. @Absorbing check
            if (!isStuttering && !spec.absorbings.isEmpty()) {
                List<String> matchingAbs = SafetyEvaluator.evaluateMatchingAbsorbings(
                        spec.specInstance, spec.absorbings, current);
                if (!matchingAbs.isEmpty()) {
                    String absName = matchingAbs.get(0);
                    ExecutionTrace<S> trace = new ExecutionTrace<>(initialState, List.copyOf(traceSteps));
                    Violation v = new Violation(
                            Violation.Kind.ABSORBING,
                            absName,
                            "Absorbing state " + current + " satisfying @" + absName
                                    + " mutated to " + nextState + " via action '" + action.name + "'",
                            trace,
                            List.of());
                    return new TrialResult<>(
                            executedSteps, initChoiceEnd, List.copyOf(stepSlices), tape.consumedChoices(), v);
                }
            }

            // 3. @Action(idempotent = true) check
            if (action.idempotent) {
                IdempotenceFailure<S> idempFailure = SafetyEvaluator.checkIdempotenceRaw(
                        spec.specInstance,
                        action.name,
                        action.invoker,
                        nextState,
                        args,
                        spec.allowedValueTypes);
                if (idempFailure != null) {
                    List<TraceStep<S>> stepsWithBoth = new ArrayList<>(traceSteps.size() + 1);
                    stepsWithBoth.addAll(traceSteps);
                    stepsWithBoth.add(idempFailure.secondStep());
                    ExecutionTrace<S> idempTrace = new ExecutionTrace<>(initialState, List.copyOf(stepsWithBoth));
                    Violation v = new Violation(
                            Violation.Kind.IDEMPOTENCE,
                            action.name,
                            idempFailure.reason(),
                            idempTrace,
                            List.of());
                    return new TrialResult<>(
                            executedSteps, initChoiceEnd, List.copyOf(stepSlices), tape.consumedChoices(), v);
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

    private static <S> Violation checkInvariants(
            Object specInstance,
            List<NamedMethod> invariants,
            S initialState,
            S state,
            List<TraceStep<S>> steps) {
        PropertyFailure failure = SafetyEvaluator.evaluateFirstInvariantFailure(specInstance, invariants, state);
        if (failure == null) {
            return null;
        }
        ExecutionTrace<S> trace = new ExecutionTrace<>(initialState, List.copyOf(steps));
        return new Violation(
                Violation.Kind.INVARIANT,
                failure.propertyName(),
                failure.message(),
                trace,
                List.of());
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

    private static final long DEFAULT_LOCAL_DATE_MAX_EPOCH_DAY = 36_524L; // 2069-12-31

    private static ParamGenerator buildParamGenerator(
            String actionName,
            Parameter param,
            int index,
            Map<Class<?>, ArbitraryGenerator<?>> customGenerators) {
        Class<?> type = param.getType();
        String desc = param.getName() + " (arg" + index + ", type " + type.getSimpleName() + ")";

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
            ArbitraryGenerator<?> custom = customGenerators.get(type);
            if (custom != null) {
                return custom::draw;
            }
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
            if (type == boolean.class || type == Boolean.class) {
                return ChoiceTape::chooseBoolean;
            }
            if (type.isEnum()) {
                return buildEnumGenerator(actionName, desc, type);
            }
            if (type == LocalDate.class) {
                long min = arb.min();
                long max = arb.max();
                if (min > max
                        || min < LocalDate.MIN.toEpochDay()
                        || max > LocalDate.MAX.toEpochDay()) {
                    throw new IllegalArgumentException(
                            "Action '" + actionName + "' parameter " + desc
                                    + " has invalid LocalDate @Arbitrary(min=" + min + ", max=" + max + ")");
                }
                long effectiveMax = (min == 0L && max == 1_000_000L)
                        ? DEFAULT_LOCAL_DATE_MAX_EPOCH_DAY
                        : max;
                return tape -> LocalDate.ofEpochDay(tape.chooseLong(min, effectiveMax));
            }
            if (type == Instant.class) {
                long min = arb.min();
                long max = arb.max();
                if (min > max
                        || min < Instant.MIN.getEpochSecond()
                        || max > Instant.MAX.getEpochSecond()) {
                    throw new IllegalArgumentException(
                            "Action '" + actionName + "' parameter " + desc
                                    + " has invalid Instant @Arbitrary(min=" + min + ", max=" + max + ")");
                }
                return tape -> Instant.ofEpochSecond(tape.chooseLong(min, max));
            }
            throw new IllegalArgumentException(
                    "Action '" + actionName + "' parameter " + desc
                            + " uses @Arbitrary on unsupported type " + type.getName()
                            + " (register a custom generator via PropertyOptions.withGenerator(...))");
        }

        if (type.isEnum()) {
            return buildEnumGenerator(actionName, desc, type);
        }

        if (type == boolean.class || type == Boolean.class) {
            return ChoiceTape::chooseBoolean;
        }

        throw new IllegalArgumentException(
                "Action '" + actionName + "' parameter " + desc
                        + " is not supported by PropertyExplorer (expected Enum, boolean/Boolean,"
                        + " @Range int/Integer, @Domain String, or @Arbitrary BigDecimal/String/int/long/boolean/Enum/LocalDate/Instant/custom)");
    }

    private static ParamGenerator buildEnumGenerator(String actionName, String desc, Class<?> enumType) {
        Object[] constants = enumType.getEnumConstants();
        if (constants == null || constants.length == 0) {
            throw new IllegalArgumentException(
                    "Action '" + actionName + "' parameter " + desc + " has an empty enum domain");
        }
        List<Object> list = List.copyOf(Arrays.asList(constants));
        return tape -> tape.chooseFrom(list);
    }

    // -------------------------------------------------------------------------
    // Spec Parsing (delegated to shared SpecReflection)
    // -------------------------------------------------------------------------

    @SuppressWarnings("unchecked")
    private static <S> ParsedSpec<S> parseSpec(
            Object specInstance,
            Set<Class<?>> allowedValueTypes,
            Map<Class<?>, ArbitraryGenerator<?>> customGenerators) {
        Class<?> specClass = specInstance.getClass();
        String workflowName = SpecReflection.resolveWorkflowName(specClass);
        List<Method> allMethods = SpecReflection.collectCanonicalMethods(specClass);

        Method initMethod = SpecReflection.findSingleInitialStateMethod(specClass, allMethods);
        List<S> rawInitialStates =
                SpecReflection.resolveInitialStates(specInstance, initMethod, allowedValueTypes);
        Class<S> stateClass = (Class<S>) rawInitialStates.get(0).getClass();

        // Deduplicate & sort canonically using shared CanonicalSerializer
        List<S> sortedInits = new ArrayList<>(rawInitialStates);
        sortedInits.sort(Comparator.comparing(CanonicalSerializer::serialize));
        List<S> initialStates = List.copyOf(new LinkedHashSet<>(sortedInits));

        List<ActionSpec> actions = parseActions(allMethods, stateClass, customGenerators);
        List<NamedMethod> invariants = SpecReflection.parseStatePredicates(allMethods, Invariant.class, stateClass);
        List<StepInvariantMeta> stepInvariants = SpecReflection.parseStepInvariants(allMethods, stateClass);
        List<NamedMethod> absorbings = SpecReflection.parseStatePredicates(allMethods, Absorbing.class, stateClass);

        return new ParsedSpec<>(
                specInstance,
                workflowName,
                initialStates,
                actions,
                invariants,
                stepInvariants,
                absorbings,
                allowedValueTypes);
    }

    private static List<ActionSpec> parseActions(
            List<Method> methods,
            Class<?> stateClass,
            Map<Class<?>, ArbitraryGenerator<?>> customGenerators) {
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
                generators.add(buildParamGenerator(actionName, params[i], i, customGenerators));
            }
            actions.add(new ActionSpec(
                    actionName, m, SpecReflection.invokerFor(m), ann.idempotent(), List.copyOf(generators)));
        }
        actions.sort(Comparator.comparing((ActionSpec a) -> a.name)
                .thenComparing(a -> a.method.getName())
                .thenComparing(a -> SpecReflection.paramTypesKey(a.method)));
        return List.copyOf(actions);
    }

    private static long elapsedMillis(long startNanos) {
        return Math.max(0L, (System.nanoTime() - startNanos) / 1_000_000L);
    }

    @FunctionalInterface
    private interface ParamGenerator {
        Object draw(ChoiceTape tape);
    }

    private record ActionSpec(
            String name,
            Method method,
            MethodInvoker invoker,
            boolean idempotent,
            List<ParamGenerator> params) {}

    private record ParsedSpec<S>(
            Object specInstance,
            String workflowName,
            List<S> initialStates,
            List<ActionSpec> actions,
            List<NamedMethod> invariants,
            List<StepInvariantMeta> stepInvariants,
            List<NamedMethod> absorbings,
            Set<Class<?>> allowedValueTypes) {}
}
