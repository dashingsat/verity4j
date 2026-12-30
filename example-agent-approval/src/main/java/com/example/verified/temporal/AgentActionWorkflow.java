package com.example.verified.temporal;

import com.example.verified.spec.ApprovalState;
import com.example.verified.spec.Reviewer;
import io.temporal.workflow.QueryMethod;
import io.temporal.workflow.SignalMethod;
import io.temporal.workflow.WorkflowInterface;
import io.temporal.workflow.WorkflowMethod;
import io.verifiedworkflow.temporal.ObservedTransition;
import java.util.List;

@WorkflowInterface
public interface AgentActionWorkflow {

    @WorkflowMethod
    ApprovalState run(ApprovalRequest request);

    @SignalMethod
    void humanApprove(Reviewer reviewer, int planVersion);

    @SignalMethod
    void humanReject(Reviewer reviewer, int planVersion);

    @SignalMethod
    void agentAmendPlan(String newDescription);

    @SignalMethod
    void operatorAbort();

    @QueryMethod
    ApprovalState getState();

    @QueryMethod
    String getPlanDescription();

    @QueryMethod
    List<ObservedTransition> getObservedTrace();
}
