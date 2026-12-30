package io.verifiedworkflow.core.engine;

import java.util.List;

public record Violation(
        Kind kind,
        String propertyName,
        String message,
        ExecutionTrace<?> prefix,
        List<TraceStep<?>> cycle) {

    public enum Kind {
        INVARIANT,
        IDEMPOTENCE,
        ABSORBING,
        DEADLOCK,
        LIVENESS,
        LEADS_TO,
        STATE_LIMIT,
        STEP_INVARIANT,
        ALWAYS_EVENTUALLY,
        EVENTUALLY_ALWAYS,
        DEAD_EFFECT
    }
}
