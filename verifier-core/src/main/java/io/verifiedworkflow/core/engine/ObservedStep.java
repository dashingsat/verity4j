package io.verifiedworkflow.core.engine;

import java.util.List;

public record ObservedStep<S>(
        String actionName,
        List<Object> args,
        S resultingState,
        String note) {

    public static <S> ObservedStep<S> of(String actionName, S resultingState) {
        return new ObservedStep<>(actionName, List.of(), resultingState, "");
    }
}
