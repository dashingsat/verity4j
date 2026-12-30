package io.verifiedworkflow.core.engine;

import io.verifiedworkflow.core.effect.Effect;
import java.util.List;

public record TraceStep<S>(
        String actionName,
        List<Object> args,
        S resultingState,
        List<? extends Effect> effects,
        String note) {}
