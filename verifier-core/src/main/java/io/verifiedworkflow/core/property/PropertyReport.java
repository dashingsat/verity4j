package io.verifiedworkflow.core.property;

import io.verifiedworkflow.core.engine.Violation;

public record PropertyReport<S>(
        String workflowName,
        boolean passed,
        int trialsExecuted,
        int totalStepsExecuted,
        Violation failure,
        String replayToken,
        int originalFailingSteps,
        int shrunkFailingSteps,
        long elapsedMs) {

    public void assertPassed() {
        if (passed) {
            return;
        }
        StringBuilder sb = new StringBuilder();
        sb.append("Property exploration FAILED for workflow '").append(workflowName).append("'")
                .append(" (trials=").append(trialsExecuted)
                .append(", totalSteps=").append(totalStepsExecuted)
                .append(", elapsed=").append(elapsedMs).append(" ms)\n");
        if (failure != null) {
            sb.append("Violation [").append(failure.kind()).append("] ")
                    .append(failure.propertyName()).append(": ")
                    .append(failure.message()).append('\n');
            if (failure.prefix() != null) {
                sb.append("Counterexample (shrunkSteps=")
                        .append(shrunkFailingSteps)
                        .append(", originalSteps=")
                        .append(originalFailingSteps)
                        .append("):\n")
                        .append(failure.prefix().prettyPrint());
            }
        }
        if (replayToken != null) {
            sb.append("Replay token: ").append(replayToken).append('\n');
        }
        throw new AssertionError(sb.toString());
    }
}
