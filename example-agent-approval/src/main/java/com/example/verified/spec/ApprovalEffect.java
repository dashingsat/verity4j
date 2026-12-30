package com.example.verified.spec;

import io.verifiedworkflow.core.effect.Effect;

/**
 * Blood-inspired explicit typed side effects emitted by AgentActionSpec.
 */
public sealed interface ApprovalEffect extends Effect permits
        ApprovalEffect.ExecuteTool,
        ApprovalEffect.ProbeToolStatus,
        ApprovalEffect.CompensateTool {

    record ExecuteTool(int version, int attempt) implements ApprovalEffect {}

    record ProbeToolStatus(int version) implements ApprovalEffect {}

    record CompensateTool(int version) implements ApprovalEffect {}
}
