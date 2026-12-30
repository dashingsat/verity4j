package com.example.verified.purityfixtures.mutablestate;

import com.example.verified.spec.ApprovalEffect;
import com.example.verified.spec.ApprovalState;
import io.verifiedworkflow.core.annotation.Action;
import io.verifiedworkflow.core.annotation.InitialState;
import io.verifiedworkflow.core.annotation.VerifiedWorkflow;
import io.verifiedworkflow.core.effect.StepResult;

/**
 * Isolated M7 sabotage fixture injecting mutable instance state into a @VerifiedWorkflow spec
 * (Section 6.3.5 M7 / REQ-PURITY-004).
 */
@VerifiedWorkflow(name = "MutableStateSpec")
public final class MutableStateSpec {

    private int dirty = 0;

    @InitialState
    public ApprovalState initialState() {
        return ApprovalState.initial();
    }

    @Action
    public StepResult<ApprovalState, ApprovalEffect> mutateField(ApprovalState s) {
        dirty++;
        return StepResult.noOp(s, "dirty=" + dirty);
    }
}
