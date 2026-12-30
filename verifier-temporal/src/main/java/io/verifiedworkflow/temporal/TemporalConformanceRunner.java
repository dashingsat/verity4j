package io.verifiedworkflow.temporal;

import io.temporal.testing.TestWorkflowEnvironment;
import io.verifiedworkflow.core.engine.ExecutionTrace;
import io.verifiedworkflow.core.engine.TraceConformanceVerifier;
import io.verifiedworkflow.core.engine.VerificationReport;
import java.util.Map;
import java.util.Objects;

/**
 * Replays every @Goal trace synthesized by JavaModelChecker inside isolated
 * Temporal TestWorkflowEnvironment instances and validates both final state
 * equality and full step-by-step StateGraph conformance.
 */
public final class TemporalConformanceRunner {

    private TemporalConformanceRunner() {}

    public static <S> void replayAllGoals(
            VerificationReport<S> report,
            TemporalConformanceDriver<S> driver) {
        Objects.requireNonNull(report, "report must not be null");
        Objects.requireNonNull(driver, "driver must not be null");

        if (!report.passed()) {
            throw new IllegalStateException(
                    "Cannot replay goals for failed VerificationReport '"
                            + report.workflowName() + "' ("
                            + report.violations().size() + " violation(s))");
        }
        if (report.goalTraces() == null || report.goalTraces().isEmpty()) {
            throw new IllegalStateException(
                    "Cannot replay goals for VerificationReport '"
                            + report.workflowName() + "': goalTraces is empty");
        }
        if (report.graph() == null) {
            throw new IllegalStateException(
                    "Cannot replay goals for VerificationReport '"
                            + report.workflowName() + "': StateGraph is null");
        }

        for (Map.Entry<String, ExecutionTrace<S>> entry : report.goalTraces().entrySet()) {
            String goalName = entry.getKey();
            ExecutionTrace<S> expectedTrace = entry.getValue();
            if (expectedTrace == null) {
                throw new IllegalStateException(
                        "Expected ExecutionTrace is null for goal '" + goalName + "'");
            }

            TestWorkflowEnvironment testEnv = TestWorkflowEnvironment.newInstance();
            try {
                ReplayOutcome<S> outcome;
                try {
                    outcome = driver.replay(testEnv, goalName, expectedTrace);
                } catch (AssertionError | RuntimeException e) {
                    throw e;
                } catch (Exception e) {
                    throw new RuntimeException(
                            "TemporalConformanceDriver threw a checked exception while replaying goal '"
                                    + goalName + "'",
                            e);
                }

                if (outcome == null) {
                    throw new AssertionError(
                            "TemporalConformanceDriver returned null ReplayOutcome for goal '"
                                    + goalName + "'");
                }

                S expectedFinal = expectedTrace.finalState();
                S actualFinal = outcome.finalState();
                if (!Objects.equals(actualFinal, expectedFinal)) {
                    throw new AssertionError(
                            "Final state mismatch for goal '" + goalName
                                    + "': expected " + expectedFinal
                                    + " but observed " + actualFinal);
                }

                TraceConformanceVerifier.ConformanceResult conformance =
                        TraceConformanceVerifier.verify(
                                report.graph(),
                                outcome.initialState(),
                                outcome.observedSteps());
                if (!conformance.valid()) {
                    throw new AssertionError(
                            "TraceConformanceVerifier rejected Temporal trace for goal '"
                                    + goalName + "': " + conformance.message());
                }
            } finally {
                testEnv.close();
            }
        }
    }
}
