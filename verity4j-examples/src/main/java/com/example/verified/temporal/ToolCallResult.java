package com.example.verified.temporal;

/**
 * Oracle-free outcome returned by {@link ToolExecutionActivities#executeTool}.
 */
public final class ToolCallResult {

    public enum Outcome {
        SUCCEEDED,
        FAILED_CLEANLY,
        TIMED_OUT_AMBIGUOUSLY
    }

    private Outcome outcome;

    public ToolCallResult() {}

    public ToolCallResult(Outcome outcome) {
        this.outcome = outcome;
    }

    public Outcome getOutcome() {
        return outcome;
    }
}
