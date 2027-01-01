package io.verity4j.temporal.testing;

import io.verity4j.core.effect.ObservedStep;
import java.util.List;

/**
 * Outcome returned by a TemporalConformanceDriver replay inside TestWorkflowEnvironment.
 */
public record ReplayOutcome<S>(
        S initialState,
        S finalState,
        List<ObservedStep<S>> observedSteps) {}
