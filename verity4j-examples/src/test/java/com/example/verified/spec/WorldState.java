package com.example.verified.spec;

import java.util.Objects;

/**
 * Closed-world formal verification state composing workflow-observable {@link ApprovalState}
 * with the external target's ground-truth {@link ExternalState} and {@code remoteAppliedVersion}.
 */
public record WorldState(
        ApprovalState workflow,
        ExternalState remoteState,
        int remoteAppliedVersion) {

    public WorldState {
        Objects.requireNonNull(workflow, "workflow");
        Objects.requireNonNull(remoteState, "remoteState");
    }

    public static WorldState initial() {
        return new WorldState(ApprovalState.initial(), ExternalState.NotApplied, 0);
    }
}
