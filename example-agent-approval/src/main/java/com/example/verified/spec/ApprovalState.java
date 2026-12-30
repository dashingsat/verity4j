package com.example.verified.spec;

import java.util.Objects;
import java.util.Set;

/**
 * Immutable Java record representing the complete formal state of AgentActionSpec.
 */
public record ApprovalState(
        WorkflowPhase phase,
        int version,
        Set<Reviewer> approvals,
        boolean abortRequested,
        ExternalState externalState,
        int executedVersion,
        int attempts) {

    public ApprovalState {
        Objects.requireNonNull(phase, "phase");
        Objects.requireNonNull(externalState, "externalState");
        approvals = approvals == null ? Set.of() : Set.copyOf(approvals);
    }

    public static ApprovalState initial() {
        return new ApprovalState(
                WorkflowPhase.PendingReview,
                1,
                Set.of(),
                false,
                ExternalState.NotApplied,
                0,
                0);
    }
}
