package io.verifiedworkflow.core.effect;

import java.util.List;

/**
 * Result of applying a pure @Action transition.
 */
public record StepResult<S, E extends Effect>(
        S nextState,
        List<E> effects,
        String note,
        boolean isDisabled) {

    public static <S, E extends Effect> StepResult<S, E> disabled() {
        return new StepResult<>(null, List.of(), "disabled", true);
    }

    public static <S, E extends Effect> StepResult<S, E> noOp(S state, String note) {
        return new StepResult<>(state, List.of(), note == null ? "" : note, false);
    }

    public static <S, E extends Effect> StepResult<S, E> of(S nextState, String note) {
        return new StepResult<>(nextState, List.of(), note == null ? "" : note, false);
    }

    public static <S, E extends Effect> StepResult<S, E> of(S nextState, E effect, String note) {
        return new StepResult<>(nextState, effect == null ? List.of() : List.of(effect), note == null ? "" : note, false);
    }

    public static <S, E extends Effect> StepResult<S, E> of(S nextState, List<E> effects, String note) {
        return new StepResult<>(nextState, effects == null ? List.of() : List.copyOf(effects), note == null ? "" : note, false);
    }
}
