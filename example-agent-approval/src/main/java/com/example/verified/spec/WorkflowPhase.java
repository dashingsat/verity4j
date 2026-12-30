package com.example.verified.spec;

public enum WorkflowPhase {
    PendingReview,
    Escalated,
    Executing,
    Reconciling,
    Compensating,
    Completed,
    RolledBack,
    Aborted,
    Rejected,
    Expired,
    Failed;

    public boolean isReviewPhase() {
        return this == PendingReview || this == Escalated;
    }

    public boolean isActiveExecutionPhase() {
        return this == Executing || this == Reconciling || this == Compensating;
    }

    public boolean isTerminal() {
        return this == Completed
                || this == RolledBack
                || this == Aborted
                || this == Rejected
                || this == Expired
                || this == Failed;
    }
}
