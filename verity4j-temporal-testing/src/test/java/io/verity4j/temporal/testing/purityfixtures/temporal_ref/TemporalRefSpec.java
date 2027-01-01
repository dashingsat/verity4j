package io.verity4j.temporal.testing.purityfixtures.temporal_ref;

import io.temporal.workflow.Workflow;
import io.verity4j.core.annotation.Action;
import io.verity4j.core.annotation.InitialState;
import io.verity4j.core.annotation.VerifiedWorkflow;
import io.verity4j.core.effect.Effect;
import io.verity4j.core.effect.StepResult;

@VerifiedWorkflow(name = "TemporalRefSpec")
public class TemporalRefSpec {

    public record RefState(String workflowId) {}

    @InitialState
    public RefState initial() {
        return new RefState("init");
    }

    @Action
    public StepResult<RefState, Effect> readTemporalWorkflowInfo(RefState s) {
        String id = Workflow.getInfo().getWorkflowId();
        return StepResult.of(new RefState(id), "read-temporal");
    }
}
