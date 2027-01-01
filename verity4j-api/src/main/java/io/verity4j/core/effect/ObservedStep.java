package io.verity4j.core.effect;

import java.util.List;

/**
 * Immutable observation of a single runtime workflow transition, capturing the action name,
 * arguments, resulting state, emitted effects, and an optional diagnostic note.
 *
 * @param <S> workflow state type
 * @param actionName name of the observed action
 * @param args immutable action arguments (normalized from {@code null} to an empty list)
 * @param resultingState state observed immediately after the action
 * @param emittedEffects immutable list of effects emitted by the action (normalized from {@code null} to an empty list)
 * @param note diagnostic note (normalized from {@code null} to {@code ""})
 */
public record ObservedStep<S>(
        String actionName,
        List<Object> args,
        S resultingState,
        List<Effect> emittedEffects,
        String note) {

    public ObservedStep {
        args = args == null ? List.of() : List.copyOf(args);
        emittedEffects = emittedEffects == null ? List.of() : List.copyOf(emittedEffects);
        note = note == null ? "" : note;
    }

    public static <S> ObservedStep<S> of(String actionName, S resultingState) {
        return new ObservedStep<>(actionName, List.of(), resultingState, List.of(), "");
    }

    public static <S> ObservedStep<S> of(
            String actionName, S resultingState, List<? extends Effect> emittedEffects) {
        List<Effect> copied = emittedEffects == null ? List.of() : List.copyOf(emittedEffects);
        return new ObservedStep<>(actionName, List.of(), resultingState, copied, "");
    }

    public static <S> ObservedStep<S> of(
            String actionName, List<Object> args, S resultingState, String note) {
        return new ObservedStep<>(actionName, args, resultingState, List.of(), note);
    }

    public static <S> ObservedStep<S> of(
            String actionName,
            List<Object> args,
            S resultingState,
            List<? extends Effect> emittedEffects,
            String note) {
        List<Effect> copied = emittedEffects == null ? List.of() : List.copyOf(emittedEffects);
        return new ObservedStep<>(actionName, args, resultingState, copied, note);
    }
}
