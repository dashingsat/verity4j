package com.example.verified.temporal;

import com.example.verified.spec.AgentActionSpec;
import com.example.verified.spec.ApprovalEffect;
import com.example.verified.spec.ApprovalState;
import com.example.verified.spec.Reviewer;
import com.example.verified.spec.WorkflowPhase;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.temporal.activity.ActivityOptions;
import io.temporal.common.RetryOptions;
import io.temporal.failure.ActivityFailure;
import io.temporal.failure.ApplicationFailure;
import io.temporal.workflow.Workflow;
import io.verity4j.core.effect.EffectDispatcher;
import io.verity4j.core.effect.Outcome;
import io.verity4j.core.effect.StepResult;
import io.verity4j.temporal.ObservedTransition;
import io.verity4j.temporal.TemporalEffectRunner;
import java.time.Duration;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;

/**
 * Thin Temporal workflow shell delegating 100% of state transition decisions to the
 * formally verified {@link AgentActionSpec}, and dispatching every emitted
 * {@link ApprovalEffect} via {@link TemporalEffectRunner} / {@link EffectDispatcher}
 * and sealed {@link Outcome} failure algebra.
 *
 * <p>Implements the REQ-TEMP-003 retry split:
 * <ul>
 *   <li>{@code executeTool} runs with {@code maximumAttempts = 1} so ambiguous outcomes
 *       are reconciled explicitly by {@link AgentActionSpec}.</li>
 *   <li>{@code probeToolStatus} and {@code compensateTool} run with multi-attempt
 *       Temporal transport retries.</li>
 * </ul>
 */
public class AgentActionWorkflowImpl implements AgentActionWorkflow {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    private final AgentActionSpec spec = new AgentActionSpec();
    private ApprovalState state = spec.initialState();
    private String planDescription = "";
    private final List<ObservedTransition> observedTrace = new ArrayList<>();
    private final List<ApprovalState> traceStates = new ArrayList<>();
    private final List<List<ApprovalEffect>> traceDispatchedEffects = new ArrayList<>();
    private final Deque<ApprovalEffect> pendingEffects = new ArrayDeque<>();
    private final Deque<Integer> pendingEffectTraceIndices = new ArrayDeque<>();

    private final ToolExecutionActivities executeActivities =
            Workflow.newActivityStub(
                    ToolExecutionActivities.class,
                    ActivityOptions.newBuilder()
                            .setStartToCloseTimeout(Duration.ofSeconds(30))
                            .setRetryOptions(RetryOptions.newBuilder()
                                    .setMaximumAttempts(1)
                                    .build())
                            .build());

    private final ToolExecutionActivities reliableActivities =
            Workflow.newActivityStub(
                    ToolExecutionActivities.class,
                    ActivityOptions.newBuilder()
                            .setStartToCloseTimeout(Duration.ofSeconds(30))
                            .setRetryOptions(RetryOptions.newBuilder()
                                    .setInitialInterval(Duration.ofMillis(100))
                                    .setBackoffCoefficient(1.5)
                                    .setMaximumInterval(Duration.ofSeconds(5))
                                    .setMaximumAttempts(5)
                                    .build())
                            .build());

    @Override
    public ApprovalState run(ApprovalRequest request) {
        if (request == null) {
            throw ApplicationFailure.newNonRetryableFailure(
                    "ApprovalRequest must not be null", "INVALID_REQUEST");
        }

        this.planDescription = request.getPlanDescription() == null ? "" : request.getPlanDescription();
        long escalationSec = request.getEscalationTimeoutSeconds() > 0
                ? request.getEscalationTimeoutSeconds()
                : 60L;
        long expirySec = request.getExpiryTimeoutSeconds() > 0
                ? request.getExpiryTimeoutSeconds()
                : 60L;
        String workflowId = Workflow.getInfo().getWorkflowId();
        EffectDispatcher<ApprovalEffect, Void> effectDispatcher =
                effect -> dispatchEffect(workflowId, request, effect);

        while (!state.phase().isTerminal() || !pendingEffects.isEmpty()) {
            if (!pendingEffects.isEmpty()) {
                TemporalEffectRunner.dispatchQueue(pendingEffects, effectDispatcher);
            } else if (state.phase().isReviewPhase()) {
                int observedVersion = state.version();
                if (state.phase() == WorkflowPhase.PendingReview) {
                    boolean changed = Workflow.await(
                            Duration.ofSeconds(escalationSec),
                            () -> !pendingEffects.isEmpty()
                                    || state.phase() != WorkflowPhase.PendingReview
                                    || state.version() != observedVersion);
                    if (!changed
                            && state.phase() == WorkflowPhase.PendingReview
                            && state.version() == observedVersion) {
                        applyStep("escalationTimerFired", List.of(), spec.escalationTimerFired(state));
                    }
                } else if (state.phase() == WorkflowPhase.Escalated) {
                    boolean changed = Workflow.await(
                            Duration.ofSeconds(expirySec),
                            () -> !pendingEffects.isEmpty()
                                    || state.phase() != WorkflowPhase.Escalated
                                    || state.version() != observedVersion);
                    if (!changed
                            && state.phase() == WorkflowPhase.Escalated
                            && state.version() == observedVersion) {
                        applyStep("expiryTimerFired", List.of(), spec.expiryTimerFired(state));
                    }
                }
            } else {
                throw new IllegalStateException(
                        "Workflow in non-terminal phase " + state.phase() + " with no pending effects");
            }
        }

        if (request.getPostTerminalLingerSeconds() > 0) {
            Workflow.sleep(Duration.ofSeconds(request.getPostTerminalLingerSeconds()));
        }

        return state;
    }

    private Void dispatchEffect(
            String workflowId, ApprovalRequest request, ApprovalEffect effect) {
        int traceIndex = pendingEffectTraceIndices.removeFirst();
        switch (effect) {
            case ApprovalEffect.ExecuteTool(int version, int attempt) -> {
                recordDispatchedEffect(traceIndex, effect);
                String idempotencyKey = workflowId + "-v" + version;
                Outcome<Void, String> outcome = invokeExecuteTool(
                        workflowId, request.getActionType(), version, attempt, idempotencyKey);
                handleExecuteOutcome(workflowId, idempotencyKey, outcome);
            }
            case ApprovalEffect.ProbeToolStatus(int version) -> {
                recordDispatchedEffect(traceIndex, effect);
                String idempotencyKey = workflowId + "-v" + version;
                boolean applied = reliableActivities.probeToolStatus(workflowId, idempotencyKey);
                if (applied) {
                    applyStep("probeConfirmedApplied", List.of(), spec.probeConfirmedApplied(state));
                } else {
                    applyStep("probeConfirmedNotApplied", List.of(), spec.probeConfirmedNotApplied(state));
                }
            }
            case ApprovalEffect.CompensateTool(int version) -> {
                recordDispatchedEffect(traceIndex, effect);
                String idempotencyKey = workflowId + "-v" + version;
                reliableActivities.compensateTool(workflowId, idempotencyKey);
                applyStep("compensationSucceeded", List.of(), spec.compensationSucceeded(state));
            }
        }
        return null;
    }

    private void recordDispatchedEffect(int traceIndex, ApprovalEffect effect) {
        List<ApprovalEffect> slotEffects = traceDispatchedEffects.get(traceIndex);
        slotEffects.add(effect);
        ObservedTransition existing = observedTrace.get(traceIndex);
        observedTrace.set(
                traceIndex,
                ObservedTransition.from(
                        existing.getActionName(),
                        existing.getArgs(),
                        traceStates.get(traceIndex),
                        slotEffects,
                        existing.getNote(),
                        MAPPER));
    }

    private Outcome<Void, String> invokeExecuteTool(
            String workflowId,
            String actionType,
            int version,
            int attempt,
            String idempotencyKey) {
        try {
            ToolCallResult result = executeActivities.executeTool(
                    workflowId,
                    actionType,
                    planDescription,
                    version,
                    attempt,
                    idempotencyKey);
            if (result == null || result.getOutcome() == null) {
                return new Outcome.TransientFailure<>("Null tool execution result", null);
            }
            return switch (result.getOutcome()) {
                case SUCCEEDED -> new Outcome.Succeeded<>(null);
                case FAILED_CLEANLY -> new Outcome.CleanFailure<>(
                        "FAILED_CLEANLY", "Tool failed cleanly without side effect");
                case TIMED_OUT_AMBIGUOUSLY -> new Outcome.AmbiguousTimeout<>(
                        "Tool timed out ambiguously");
            };
        } catch (ActivityFailure failure) {
            return new Outcome.TransientFailure<>("executeTool activity failure", failure);
        }
    }

    private void handleExecuteOutcome(
            String workflowId, String idempotencyKey, Outcome<Void, String> outcome) {
        switch (outcome) {
            case Outcome.Succeeded<Void, String> ignored ->
                    applyStep("toolSucceeded", List.of(), spec.toolSucceeded(state));
            case Outcome.CleanFailure<Void, String> ignored ->
                    applyStep("toolFailedCleanly", List.of(), spec.toolFailedCleanly(state));
            case Outcome.AmbiguousTimeout<Void, String> ignored ->
                    applyStep("toolTimedOut", List.of(), spec.toolTimedOut(state));
            case Outcome.TransientFailure<Void, String> ignored ->
                    applyStep("toolTimedOut", List.of(), spec.toolTimedOut(state));
        }
    }

    @Override
    public void humanApprove(Reviewer reviewer, int planVersion) {
        List<Object> args = new ArrayList<>(2);
        args.add(reviewer);
        args.add(planVersion);
        applyStep("humanApprove", args, spec.humanApprove(state, reviewer, planVersion));
    }

    @Override
    public void humanReject(Reviewer reviewer, int planVersion) {
        List<Object> args = new ArrayList<>(2);
        args.add(reviewer);
        args.add(planVersion);
        applyStep("humanReject", args, spec.humanReject(state, reviewer, planVersion));
    }

    @Override
    public void agentAmendPlan(String newDescription) {
        if (applyStep("agentAmendPlan", List.of(), spec.agentAmendPlan(state))) {
            if (newDescription != null) {
                this.planDescription = newDescription;
            }
        }
    }

    @Override
    public void operatorAbort() {
        applyStep("operatorAbort", List.of(), spec.operatorAbort(state));
    }

    @Override
    public ApprovalState getState() {
        return state;
    }

    @Override
    public String getPlanDescription() {
        return planDescription;
    }

    @Override
    public List<ObservedTransition> getObservedTrace() {
        return List.copyOf(observedTrace);
    }

    private boolean applyStep(
            String actionName,
            List<?> args,
            StepResult<ApprovalState, ApprovalEffect> result) {
        if (result == null || result.isDisabled()) {
            return false;
        }
        state = result.nextState();
        int traceIndex = observedTrace.size();
        observedTrace.add(ObservedTransition.from(
                actionName, args, state, List.of(), result.note(), MAPPER));
        traceStates.add(state);
        traceDispatchedEffects.add(new ArrayList<>());
        if (result.effects() != null) {
            for (ApprovalEffect effect : result.effects()) {
                pendingEffects.addLast(effect);
                pendingEffectTraceIndices.addLast(traceIndex);
            }
        }
        return true;
    }
}
