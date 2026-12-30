package com.example.verified.purityfixtures.clockleak;

import com.example.verified.spec.ApprovalEffect;
import com.example.verified.spec.ApprovalState;
import io.verifiedworkflow.core.annotation.Action;
import io.verifiedworkflow.core.annotation.InitialState;
import io.verifiedworkflow.core.annotation.VerifiedWorkflow;
import io.verifiedworkflow.core.effect.StepResult;
import java.time.Instant;

/**
 * Isolated M7 sabotage fixture injecting Instant.now() into a verified spec package
 * (Section 6.3.5 M7 / REQ-PURITY-003).
 */
@VerifiedWorkflow(name = "ClockLeakSpec")
public final class ClockLeakSpec {

    @InitialState
    public ApprovalState initialState() {
        return ApprovalState.initial();
    }

    @Action
    public StepResult<ApprovalState, ApprovalEffect> leakClock(ApprovalState s) {
        Instant leaked = Instant.now();
        return StepResult.noOp(s, "impure clock: " + leaked);
    }
}
