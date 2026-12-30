package com.example.verified.purityfixtures.customleak;

import com.example.verified.purityfixtures.customframework.FakeFrameworkClient;
import com.example.verified.spec.ApprovalEffect;
import com.example.verified.spec.ApprovalState;
import io.verifiedworkflow.core.annotation.Action;
import io.verifiedworkflow.core.annotation.InitialState;
import io.verifiedworkflow.core.annotation.VerifiedWorkflow;
import io.verifiedworkflow.core.effect.StepResult;

/**
 * Isolated M14 sabotage fixture that satisfies base purity rules (no Temporal/IO/clock/mutable
 * fields) but imports a class from a custom forbidden framework package ({@code v2framework}).
 */
@VerifiedWorkflow(name = "CustomFrameworkLeakSpec")
public final class CustomFrameworkLeakSpec {

    @InitialState
    public ApprovalState initialState() {
        return ApprovalState.initial();
    }

    @Action
    public StepResult<ApprovalState, ApprovalEffect> touchFramework(ApprovalState s) {
        FakeFrameworkClient client = new FakeFrameworkClient();
        return StepResult.noOp(s, "leaked custom framework: " + client.frameworkTag());
    }
}
