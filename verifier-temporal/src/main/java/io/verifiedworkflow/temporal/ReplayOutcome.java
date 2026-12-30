package io.verifiedworkflow.temporal;

import io.verifiedworkflow.core.engine.ObservedStep;
import java.util.List;

/**
 * Outcome returned by a TemporalConformanceDriver replay inside TestWorkflowEnvironment.
 */
public record ReplayOutcome<S>(
        S initialState,
        S finalState,
        List<ObservedStep<S>> observedSteps) {}
