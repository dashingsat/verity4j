package com.example.verified.temporal;

import io.temporal.activity.ActivityInterface;
import io.temporal.activity.ActivityMethod;

@ActivityInterface
public interface ToolExecutionActivities {

    @ActivityMethod
    ToolCallResult executeTool(
            String workflowId,
            String actionType,
            String planDescription,
            int version,
            int attempt,
            String idempotencyKey);

    @ActivityMethod
    boolean probeToolStatus(String workflowId, String idempotencyKey);

    @ActivityMethod
    void compensateTool(String workflowId, String idempotencyKey);
}
