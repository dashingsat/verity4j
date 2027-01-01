package io.verity4j.core.internal;

import io.verity4j.core.effect.StepResult;
import io.verity4j.core.engine.TraceStep;
import io.verity4j.core.internal.SpecReflection.MethodInvoker;
import io.verity4j.core.internal.SpecReflection.NamedMethod;
import io.verity4j.core.internal.SpecReflection.StepInvariantMeta;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;

/**
 * Shared safety-property evaluator for {@code @Invariant}, {@code @StepInvariant},
 * {@code @Absorbing}, and {@code @Action(idempotent = true)} checks.
 */
public final class SafetyEvaluator {

    public record PropertyFailure(String propertyName, String message) {}

    public record IdempotenceFailure<S>(String reason, TraceStep<S> secondStep) {}

    private SafetyEvaluator() {}

    public static <S> List<PropertyFailure> evaluateInvariants(
            Object specInstance,
            List<NamedMethod> invariants,
            S state) {
        if (invariants.isEmpty()) {
            return List.of();
        }
        List<PropertyFailure> failures = null;
        for (NamedMethod inv : invariants) {
            try {
                boolean holds = inv.invoker().invokeBoolean1(specInstance, state);
                if (!holds) {
                    if (failures == null) {
                        failures = new ArrayList<>();
                    }
                    failures.add(new PropertyFailure(
                            inv.name(),
                            "Invariant '" + inv.name() + "' failed on state " + state));
                }
            } catch (RuntimeException ex) {
                if (failures == null) {
                    failures = new ArrayList<>();
                }
                failures.add(new PropertyFailure(
                        inv.name(),
                        "Invariant '" + inv.name() + "' threw exception on state "
                                + state + ": " + ex.getMessage()));
            }
        }
        return failures == null ? List.of() : failures;
    }

    public static <S> PropertyFailure evaluateFirstInvariantFailure(
            Object specInstance,
            List<NamedMethod> invariants,
            S state) {
        for (NamedMethod inv : invariants) {
            try {
                if (!inv.invoker().invokeBoolean1(specInstance, state)) {
                    return new PropertyFailure(
                            inv.name(),
                            "Invariant '" + inv.name() + "' failed on state " + state);
                }
            } catch (RuntimeException ex) {
                return new PropertyFailure(
                        inv.name(),
                        "Invariant '" + inv.name() + "' threw exception on state "
                                + state + ": " + ex.getMessage());
            }
        }
        return null;
    }

    public static <S> List<PropertyFailure> evaluateStepInvariants(
            Object specInstance,
            List<StepInvariantMeta> stepInvariants,
            S prevState,
            String actionName,
            S nextState,
            boolean isStuttering) {
        if (stepInvariants.isEmpty()) {
            return List.of();
        }
        List<PropertyFailure> failures = null;
        for (StepInvariantMeta si : stepInvariants) {
            if (isStuttering && !si.includeStuttering()) {
                continue;
            }
            PropertyFailure failure = evaluateSingleStepInvariant(
                    specInstance, si, prevState, actionName, nextState);
            if (failure != null) {
                if (failures == null) {
                    failures = new ArrayList<>();
                }
                failures.add(failure);
            }
        }
        return failures == null ? List.of() : failures;
    }

    public static <S> PropertyFailure evaluateFirstStepInvariantFailure(
            Object specInstance,
            List<StepInvariantMeta> stepInvariants,
            S prevState,
            String actionName,
            S nextState,
            boolean isStuttering) {
        for (StepInvariantMeta si : stepInvariants) {
            if (isStuttering && !si.includeStuttering()) {
                continue;
            }
            PropertyFailure failure = evaluateSingleStepInvariant(
                    specInstance, si, prevState, actionName, nextState);
            if (failure != null) {
                return failure;
            }
        }
        return null;
    }

    private static <S> PropertyFailure evaluateSingleStepInvariant(
            Object specInstance,
            StepInvariantMeta si,
            S prevState,
            String actionName,
            S nextState) {
        try {
            boolean holds = si.takesActionName()
                    ? si.invoker().invokeBoolean3(specInstance, prevState, actionName, nextState)
                    : si.invoker().invokeBoolean2(specInstance, prevState, nextState);
            if (!holds) {
                return new PropertyFailure(
                        si.name(),
                        "Step invariant '" + si.name() + "' failed on transition " + prevState
                                + " --[" + actionName + "]--> " + nextState);
            }
            return null;
        } catch (RuntimeException ex) {
            return new PropertyFailure(
                    si.name(),
                    "Step invariant '" + si.name() + "' threw exception on transition " + prevState
                            + " --[" + actionName + "]--> " + nextState + ": " + ex.getMessage());
        }
    }

    public static <S> List<String> evaluateMatchingAbsorbings(
            Object specInstance,
            List<NamedMethod> absorbings,
            S state) {
        if (absorbings.isEmpty()) {
            return List.of();
        }
        List<String> matching = new ArrayList<>();
        for (NamedMethod abs : absorbings) {
            if (abs.invoker().invokeBoolean1(specInstance, state)) {
                matching.add(abs.name());
            }
        }
        return matching;
    }

    public static <S> IdempotenceFailure<S> checkIdempotenceRaw(
            Object specInstance,
            String actionName,
            Method actionMethod,
            S rawNext,
            List<Object> args) {
        return checkIdempotenceRaw(
                specInstance, actionName, SpecReflection.invokerFor(actionMethod), rawNext, args, Set.of());
    }

    public static <S> IdempotenceFailure<S> checkIdempotenceRaw(
            Object specInstance,
            String actionName,
            Method actionMethod,
            S rawNext,
            List<Object> args,
            Set<Class<?>> allowedValueTypes) {
        return checkIdempotenceRaw(
                specInstance, actionName, SpecReflection.invokerFor(actionMethod), rawNext, args, allowedValueTypes);
    }

    public static <S> IdempotenceFailure<S> checkIdempotenceRaw(
            Object specInstance,
            String actionName,
            MethodInvoker actionInvoker,
            S rawNext,
            List<Object> args,
            Set<Class<?>> allowedValueTypes) {
        StepResult<S, ?> second = actionInvoker.invokeAction(specInstance, rawNext, args);
        boolean becameDisabled = (second == null || second.isDisabled());
        if (!becameDisabled && second.nextState() == null) {
            throw new IllegalStateException(
                    "Enabled @Action '" + actionName
                            + "' returned null nextState on second (idempotence) invocation from " + rawNext);
        }
        if (!becameDisabled && second.nextState() != rawNext) {
            StateImmutabilityValidator.validateStateRecord(second.nextState(), allowedValueTypes);
        }
        if (becameDisabled || !second.nextState().equals(rawNext)) {
            TraceStep<S> secondStep = becameDisabled
                    ? new TraceStep<>(
                            actionName,
                            args,
                            rawNext,
                            List.of(),
                            "disabled on second invocation")
                    : new TraceStep<>(
                            actionName,
                            args,
                            second.nextState(),
                            second.effects() == null ? List.of() : List.copyOf(second.effects()),
                            second.note() == null ? "" : second.note());
            String reason = becameDisabled
                    ? "Action '" + actionName + "' became disabled on second invocation from " + rawNext
                    : "Action '" + actionName + "' changed state on second invocation: "
                            + rawNext + " -> " + second.nextState();
            return new IdempotenceFailure<>(reason, secondStep);
        }
        return null;
    }
}
