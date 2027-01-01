package com.example.verified.spec;

import io.verity4j.core.annotation.Symmetric;

public enum Reviewer {
    @Symmetric(group = "primary")
    ALICE,
    @Symmetric(group = "primary")
    BOB,
    SEC_ONCALL;

    public boolean isPrimary() {
        return this == ALICE || this == BOB;
    }

    public boolean isEscalation() {
        return this == SEC_ONCALL;
    }

    public boolean isEligible(WorkflowPhase phase) {
        if (phase == WorkflowPhase.PendingReview) {
            return isPrimary();
        }
        if (phase == WorkflowPhase.Escalated) {
            return isPrimary() || isEscalation();
        }
        return false;
    }
}
