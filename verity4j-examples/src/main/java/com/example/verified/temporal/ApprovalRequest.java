package com.example.verified.temporal;

/**
 * Input payload starting an AI Agent High-Risk Action Approval Temporal workflow.
 */
public final class ApprovalRequest {
    private String actionType;
    private String planDescription;
    private long escalationTimeoutSeconds;
    private long expiryTimeoutSeconds;
    private long postTerminalLingerSeconds;

    public ApprovalRequest() {}

    public ApprovalRequest(
            String actionType,
            String planDescription,
            long escalationTimeoutSeconds,
            long expiryTimeoutSeconds,
            long postTerminalLingerSeconds) {
        this.actionType = actionType;
        this.planDescription = planDescription;
        this.escalationTimeoutSeconds = escalationTimeoutSeconds;
        this.expiryTimeoutSeconds = expiryTimeoutSeconds;
        this.postTerminalLingerSeconds = postTerminalLingerSeconds;
    }

    public static ApprovalRequest defaultDemo(String actionType, String planDescription) {
        return new ApprovalRequest(actionType, planDescription, 25, 25, 0);
    }

    public String getActionType() {
        return actionType;
    }

    public String getPlanDescription() {
        return planDescription;
    }

    public long getEscalationTimeoutSeconds() {
        return escalationTimeoutSeconds;
    }

    public long getExpiryTimeoutSeconds() {
        return expiryTimeoutSeconds;
    }

    public long getPostTerminalLingerSeconds() {
        return postTerminalLingerSeconds;
    }
}
