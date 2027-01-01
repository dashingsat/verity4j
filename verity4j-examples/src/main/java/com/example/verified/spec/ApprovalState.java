package com.example.verified.spec;

import java.util.Objects;
import java.util.Set;

/**
 * Immutable Java record representing the pure workflow-observable state of {@link AgentActionSpec}.
 * Contains no hidden external-target oracle fields; {@code executedVersion} records only the
 * confirmed-applied version ({@code 0} until observed via {@code toolSucceeded} or
 * {@code probeConfirmedApplied}).
 */
public record ApprovalState(
        WorkflowPhase phase,
        int version,
        Set<Reviewer> approvals,
        boolean abortRequested,
        int executedVersion,
        int attempts) {

    public ApprovalState {
        Objects.requireNonNull(phase, "phase");
        approvals = approvals == null ? Set.of() : Set.copyOf(approvals);
    }

    public static ApprovalState initial() {
        return new ApprovalState(
                WorkflowPhase.PendingReview,
                1,
                Set.of(),
                false,
                0,
                0);
    }
}
