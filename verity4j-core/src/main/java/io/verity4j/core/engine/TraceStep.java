package io.verity4j.core.engine;

import io.verity4j.core.effect.Effect;
import java.util.List;

public record TraceStep<S>(
        String actionName,
        List<Object> args,
        S resultingState,
        List<? extends Effect> effects,
        String note) {}
