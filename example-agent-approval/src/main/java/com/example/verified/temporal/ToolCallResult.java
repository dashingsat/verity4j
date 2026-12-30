package com.example.verified.temporal;

/**
 * Outcome returned by ToolExecutionActivities.executeTool.
 */
public final class ToolCallResult {

    public enum Outcome {
        SUCCEEDED,
        FAILED_CLEANLY,
        TIMED_OUT_AMBIGUOUSLY
    }

    private Outcome outcome;
    private boolean appliedOnTargetAuditOnly;

    public ToolCallResult() {}

    public ToolCallResult(Outcome outcome, boolean appliedOnTargetAuditOnly) {
        this.outcome = outcome;
        this.appliedOnTargetAuditOnly = appliedOnTargetAuditOnly;
    }

    public Outcome getOutcome() {
        return outcome;
    }

    public boolean isAppliedOnTargetAuditOnly() {
        return appliedOnTargetAuditOnly;
    }
}
