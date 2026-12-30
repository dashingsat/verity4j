package com.example.verified.purityfixtures.temporaldep;

import com.example.verified.spec.ApprovalEffect;
import com.example.verified.spec.ApprovalState;
import io.temporal.workflow.Workflow;
import io.verifiedworkflow.core.annotation.Action;
import io.verifiedworkflow.core.annotation.InitialState;
import io.verifiedworkflow.core.annotation.VerifiedWorkflow;
import io.verifiedworkflow.core.effect.StepResult;

/**
 * Isolated impure fixture referencing io.temporal.workflow.Workflow inside a spec package
 * (REQ-PURITY-001 / ADV-PURE-05 negative control).
 */
@VerifiedWorkflow(name = "ImpureTemporalSpec")
public final class ImpureTemporalSpec {

    @InitialState
    public ApprovalState initialState() {
        return ApprovalState.initial();
    }

    @Action
    public StepResult<ApprovalState, ApprovalEffect> impureStep(ApprovalState s) {
        long now = Workflow.currentTimeMillis();
        return StepResult.noOp(s, "leaked Temporal SDK call at " + now);
    }
}
