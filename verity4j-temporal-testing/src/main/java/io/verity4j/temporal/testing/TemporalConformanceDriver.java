package io.verity4j.temporal.testing;

import io.temporal.testing.TestWorkflowEnvironment;
import io.verity4j.core.engine.ExecutionTrace;

/**
 * Adapter interface mapping a model-checker-synthesized ExecutionTrace onto a real
 * Temporal workflow execution inside TestWorkflowEnvironment.
 */
@FunctionalInterface
public interface TemporalConformanceDriver<S> {

    ReplayOutcome<S> replay(
            TestWorkflowEnvironment testEnv,
            String goalName,
            ExecutionTrace<S> expectedTrace) throws Exception;
}
