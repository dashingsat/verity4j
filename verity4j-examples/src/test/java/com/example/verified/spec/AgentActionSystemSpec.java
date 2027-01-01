package com.example.verified.spec;

import io.verity4j.core.annotation.Absorbing;
import io.verity4j.core.annotation.Action;
import io.verity4j.core.annotation.Eventually;
import io.verity4j.core.annotation.EventuallyAlways;
import io.verity4j.core.annotation.Fairness;
import io.verity4j.core.annotation.Goal;
import io.verity4j.core.annotation.InitialState;
import io.verity4j.core.annotation.Invariant;
import io.verity4j.core.annotation.LeadsTo;
import io.verity4j.core.annotation.Range;
import io.verity4j.core.annotation.StatePredicate;
import io.verity4j.core.annotation.StepInvariant;
import io.verity4j.core.annotation.VerifiedWorkflow;
import io.verity4j.core.effect.StepResult;
import io.verity4j.core.engine.ExecutionTrace;
import io.verity4j.core.engine.TraceStep;
import java.util.List;

/**
 * Closed-world formal system specification composing the production workflow transition logic
 * ({@link AgentActionSpec}) with the external target's ground truth ({@link ExternalState} and
 * {@code remoteAppliedVersion}).
 *
 * <p>Proves {@code noDoubleExecution}, {@code externalConsistencyAndConvergence}, liveness, and
 * synthesizes all 11 end-to-end Temporal conformance {@code @Goal} traces.
 */
@VerifiedWorkflow(name = "AgentActionSystem")
@LeadsTo(from = "abortPending", to = "abortSettled", description = "Once aborted in flight, workflow settles into Aborted or RolledBack")
public final class AgentActionSystemSpec {

    private final AgentActionSpec workflowSpec = new AgentActionSpec();

    @InitialState
    public WorldState initialState() {
        return WorldState.initial();
    }

    @Action(idempotent = true)
    public StepResult<WorldState, ApprovalEffect> humanApprove(
            WorldState w, Reviewer reviewer, @Range(min = 1, max = 2) int planVersion) {
        return liftPreservingRemote(w, workflowSpec.humanApprove(w.workflow(), reviewer, planVersion));
    }

    @Action(idempotent = true)
    public StepResult<WorldState, ApprovalEffect> humanReject(
            WorldState w, Reviewer reviewer, @Range(min = 1, max = 2) int planVersion) {
        return liftPreservingRemote(w, workflowSpec.humanReject(w.workflow(), reviewer, planVersion));
    }

    @Action
    public StepResult<WorldState, ApprovalEffect> agentAmendPlan(WorldState w) {
        return liftPreservingRemote(w, workflowSpec.agentAmendPlan(w.workflow()));
    }

    @Action(fairness = Fairness.WEAK)
    public StepResult<WorldState, ApprovalEffect> escalationTimerFired(WorldState w) {
        return liftPreservingRemote(w, workflowSpec.escalationTimerFired(w.workflow()));
    }

    @Action(fairness = Fairness.WEAK)
    public StepResult<WorldState, ApprovalEffect> expiryTimerFired(WorldState w) {
        return liftPreservingRemote(w, workflowSpec.expiryTimerFired(w.workflow()));
    }

    @Action(idempotent = true)
    public StepResult<WorldState, ApprovalEffect> operatorAbort(WorldState w) {
        return liftPreservingRemote(w, workflowSpec.operatorAbort(w.workflow()));
    }

    @Action(fairness = Fairness.WEAK, fairGroup = "execute")
    public StepResult<WorldState, ApprovalEffect> toolSucceeded(WorldState w) {
        if (w.remoteState() != ExternalState.NotApplied) {
            return StepResult.disabled();
        }
        StepResult<ApprovalState, ApprovalEffect> wfRes = workflowSpec.toolSucceeded(w.workflow());
        if (wfRes.isDisabled()) {
            return StepResult.disabled();
        }
        WorldState next = new WorldState(wfRes.nextState(), ExternalState.Applied, w.workflow().version());
        return StepResult.of(next, wfRes.effects(), wfRes.note());
    }

    @Action(fairness = Fairness.WEAK, fairGroup = "execute")
    public StepResult<WorldState, ApprovalEffect> toolFailedCleanly(WorldState w) {
        if (w.remoteState() != ExternalState.NotApplied) {
            return StepResult.disabled();
        }
        StepResult<ApprovalState, ApprovalEffect> wfRes = workflowSpec.toolFailedCleanly(w.workflow());
        if (wfRes.isDisabled()) {
            return StepResult.disabled();
        }
        WorldState next = new WorldState(wfRes.nextState(), ExternalState.NotApplied, 0);
        return StepResult.of(next, wfRes.effects(), wfRes.note());
    }

    @Action(fairness = Fairness.WEAK, fairGroup = "execute")
    public StepResult<WorldState, ApprovalEffect> toolTimedOut(WorldState w, boolean appliedOnRemote) {
        if (w.remoteState() != ExternalState.NotApplied) {
            return StepResult.disabled();
        }
        StepResult<ApprovalState, ApprovalEffect> wfRes = workflowSpec.toolTimedOut(w.workflow());
        if (wfRes.isDisabled()) {
            return StepResult.disabled();
        }
        ExternalState nextRemote = appliedOnRemote ? ExternalState.Applied : ExternalState.NotApplied;
        int nextAppliedVersion = appliedOnRemote ? w.workflow().version() : 0;
        String note = appliedOnRemote
                ? "tool timed out after apply; probing external state"
                : "tool timed out before apply; probing external state";
        WorldState next = new WorldState(wfRes.nextState(), nextRemote, nextAppliedVersion);
        return StepResult.of(next, wfRes.effects(), note);
    }

    @Action(fairness = Fairness.WEAK, fairGroup = "reconcile")
    public StepResult<WorldState, ApprovalEffect> probeConfirmedApplied(WorldState w) {
        if (w.remoteState() != ExternalState.Applied) {
            return StepResult.disabled();
        }
        return liftPreservingRemote(w, workflowSpec.probeConfirmedApplied(w.workflow()));
    }

    @Action(fairness = Fairness.WEAK, fairGroup = "reconcile")
    public StepResult<WorldState, ApprovalEffect> probeConfirmedNotApplied(WorldState w) {
        if (w.remoteState() != ExternalState.NotApplied) {
            return StepResult.disabled();
        }
        return liftPreservingRemote(w, workflowSpec.probeConfirmedNotApplied(w.workflow()));
    }

    @Action(fairness = Fairness.WEAK)
    public StepResult<WorldState, ApprovalEffect> compensationSucceeded(WorldState w) {
        if (w.remoteState() != ExternalState.Applied) {
            return StepResult.disabled();
        }
        StepResult<ApprovalState, ApprovalEffect> wfRes = workflowSpec.compensationSucceeded(w.workflow());
        if (wfRes.isDisabled()) {
            return StepResult.disabled();
        }
        WorldState next = new WorldState(wfRes.nextState(), ExternalState.RolledBack, w.remoteAppliedVersion());
        return StepResult.of(next, wfRes.effects(), wfRes.note());
    }

    private static StepResult<WorldState, ApprovalEffect> liftPreservingRemote(
            WorldState current,
            StepResult<ApprovalState, ApprovalEffect> wfResult) {
        if (wfResult.isDisabled()) {
            return StepResult.disabled();
        }
        if (wfResult.nextState() == current.workflow() && wfResult.effects().isEmpty()) {
            return StepResult.noOp(current, wfResult.note());
        }
        WorldState next = new WorldState(
                wfResult.nextState(),
                current.remoteState(),
                current.remoteAppliedVersion());
        return StepResult.of(next, wfResult.effects(), wfResult.note());
    }

    // -------------------------------------------------------------------------
    // Safety, Monotonicity & Liveness Properties
    // -------------------------------------------------------------------------

    @Invariant("No execution without distinct quorum on current version")
    public boolean noExecutionWithoutCurrentQuorum(WorldState w) {
        return workflowSpec.noExecutionWithoutCurrentQuorum(w.workflow());
    }

    @Invariant("Never re-enter Executing once external target is Applied")
    public boolean noDoubleExecution(WorldState w) {
        if (!workflowSpec.attemptsWithinBudget(w.workflow())) {
            return false;
        }
        return !(w.workflow().phase() == WorkflowPhase.Executing
                && w.remoteState() != ExternalState.NotApplied);
    }

    @Invariant("Workflow belief converges to external target ground truth")
    public boolean externalConsistencyAndConvergence(WorldState w) {
        ApprovalState wf = w.workflow();
        return switch (wf.phase()) {
            case PendingReview, Escalated, Rejected, Expired, Failed, Aborted, Executing ->
                    w.remoteState() == ExternalState.NotApplied
                            && w.remoteAppliedVersion() == 0
                            && wf.executedVersion() == 0;
            case Completed, Compensating ->
                    w.remoteState() == ExternalState.Applied
                            && wf.executedVersion() == w.remoteAppliedVersion()
                            && w.remoteAppliedVersion() == wf.version();
            case RolledBack ->
                    w.remoteState() == ExternalState.RolledBack
                            && wf.executedVersion() == w.remoteAppliedVersion()
                            && w.remoteAppliedVersion() == wf.version();
            case Reconciling ->
                    wf.executedVersion() == 0
                            && ((w.remoteState() == ExternalState.NotApplied && w.remoteAppliedVersion() == 0)
                                    || (w.remoteState() == ExternalState.Applied
                                            && w.remoteAppliedVersion() == wf.version()));
        };
    }

    @Invariant("Completed state cannot have abortRequested=true")
    public boolean abortRespected(WorldState w) {
        return workflowSpec.abortRespected(w.workflow());
    }

    @StepInvariant("Plan version never decreases")
    public boolean versionNeverDecreases(WorldState prev, WorldState next) {
        return workflowSpec.versionNeverDecreases(prev.workflow(), next.workflow());
    }

    @StepInvariant("External state never regresses from RolledBack")
    public boolean remoteStateNeverRegressesFromRolledBack(WorldState prev, WorldState next) {
        return prev.remoteState() != ExternalState.RolledBack
                || next.remoteState() == ExternalState.RolledBack;
    }

    @Absorbing("Terminal states are absorbing")
    public boolean isTerminal(WorldState w) {
        return w.workflow().phase().isTerminal();
    }

    @Eventually("Workflow always reaches a valid terminal state")
    public boolean alwaysTerminates(WorldState w) {
        return w.workflow().phase().isTerminal();
    }

    @EventuallyAlways("Workflow eventually stabilizes in a terminal phase")
    public boolean eventuallyAlwaysTerminal(WorldState w) {
        return w.workflow().phase().isTerminal();
    }

    @StatePredicate("abortPending")
    public boolean abortPending(WorldState w) {
        return workflowSpec.abortPending(w.workflow());
    }

    @StatePredicate("abortSettled")
    public boolean abortSettled(WorldState w) {
        return workflowSpec.abortSettled(w.workflow());
    }

    // -------------------------------------------------------------------------
    // 11 Closed-World @Goal Traces for Automated Temporal Conformance Replay
    // -------------------------------------------------------------------------

    @Goal("happy_path")
    public boolean goalHappyPath(ExecutionTrace<WorldState> trace) {
        WorldState end = trace.finalState();
        return end.workflow().phase() == WorkflowPhase.Completed
                && end.remoteState() == ExternalState.Applied
                && end.workflow().version() == 1
                && end.workflow().attempts() == 1
                && !trace.hasAction("escalationTimerFired")
                && !trace.hasAction("toolTimedOut");
    }

    @Goal("duplicate_approval_idempotent")
    public boolean goalDuplicateApprovalIdempotent(ExecutionTrace<WorldState> trace) {
        List<TraceStep<WorldState>> steps = trace.steps();
        if (steps.size() < 2) {
            return false;
        }
        TraceStep<WorldState> last = steps.get(steps.size() - 1);
        WorldState prevState = steps.get(steps.size() - 2).resultingState();
        return "humanApprove".equals(last.actionName())
                && prevState.workflow().phase().isReviewPhase()
                && last.args().size() == 2
                && last.args().get(0) instanceof Reviewer reviewer
                && prevState.workflow().approvals().contains(reviewer)
                && Integer.valueOf(prevState.workflow().version()).equals(last.args().get(1))
                && last.resultingState().equals(prevState);
    }

    @Goal("stale_approval_after_agent_amend")
    public boolean goalStaleApprovalAfterAgentAmend(ExecutionTrace<WorldState> trace) {
        List<TraceStep<WorldState>> steps = trace.steps();
        if (!trace.hasAction("agentAmendPlan") || steps.size() < 2) {
            return false;
        }
        TraceStep<WorldState> last = steps.get(steps.size() - 1);
        WorldState prevState = steps.get(steps.size() - 2).resultingState();
        return "humanApprove".equals(last.actionName())
                && prevState.workflow().phase().isReviewPhase()
                && prevState.workflow().version() == 2
                && last.args().size() == 2
                && last.args().get(0) instanceof Reviewer reviewer
                && reviewer.isEligible(prevState.workflow().phase())
                && Integer.valueOf(1).equals(last.args().get(1))
                && last.resultingState().equals(prevState);
    }

    @Goal("escalation_quorum")
    public boolean goalEscalationQuorum(ExecutionTrace<WorldState> trace) {
        WorldState end = trace.finalState();
        return trace.hasAction("escalationTimerFired")
                && trace.hasAction("humanApprove")
                && end.workflow().phase() == WorkflowPhase.Completed
                && end.workflow().approvals().contains(Reviewer.SEC_ONCALL);
    }

    @Goal("escalation_then_expiry")
    public boolean goalEscalationThenExpiry(ExecutionTrace<WorldState> trace) {
        return trace.hasAction("escalationTimerFired")
                && trace.hasAction("expiryTimerFired")
                && trace.finalState().workflow().phase() == WorkflowPhase.Expired;
    }

    @Goal("human_rejection")
    public boolean goalHumanRejection(ExecutionTrace<WorldState> trace) {
        return trace.hasAction("humanReject")
                && trace.finalState().workflow().phase() == WorkflowPhase.Rejected;
    }

    @Goal("ambiguous_timeout_retry_success")
    public boolean goalAmbiguousTimeoutRetrySuccess(ExecutionTrace<WorldState> trace) {
        WorldState end = trace.finalState();
        return trace.hasAction("toolTimedOut")
                && trace.hasAction("probeConfirmedNotApplied")
                && end.workflow().phase() == WorkflowPhase.Completed
                && end.workflow().attempts() == 2;
    }

    @Goal("ambiguous_timeout_already_applied")
    public boolean goalAmbiguousTimeoutAlreadyApplied(ExecutionTrace<WorldState> trace) {
        WorldState end = trace.finalState();
        return trace.hasAction("toolTimedOut")
                && trace.hasAction("probeConfirmedApplied")
                && end.workflow().phase() == WorkflowPhase.Completed
                && end.workflow().attempts() == 1;
    }

    @Goal("abort_during_ambiguous_timeout_rollback")
    public boolean goalAbortDuringAmbiguousTimeoutRollback(ExecutionTrace<WorldState> trace) {
        WorldState end = trace.finalState();
        return trace.hasAction("operatorAbort")
                && trace.hasAction("toolTimedOut")
                && trace.hasAction("probeConfirmedApplied")
                && trace.hasAction("compensationSucceeded")
                && end.workflow().phase() == WorkflowPhase.RolledBack
                && end.remoteState() == ExternalState.RolledBack;
    }

    @Goal("abort_during_unapplied_timeout_no_rollback")
    public boolean goalAbortDuringUnappliedTimeoutNoRollback(ExecutionTrace<WorldState> trace) {
        WorldState end = trace.finalState();
        return trace.hasAction("operatorAbort")
                && trace.hasAction("toolTimedOut")
                && trace.hasAction("probeConfirmedNotApplied")
                && !trace.hasAction("compensationSucceeded")
                && end.workflow().phase() == WorkflowPhase.Aborted
                && end.remoteState() == ExternalState.NotApplied;
    }

    @Goal("post_terminal_signal_ignored")
    public boolean goalPostTerminalSignalIgnored(ExecutionTrace<WorldState> trace) {
        List<TraceStep<WorldState>> steps = trace.steps();
        if (steps.size() < 2) {
            return false;
        }
        WorldState prevState = steps.get(steps.size() - 2).resultingState();
        TraceStep<WorldState> last = steps.get(steps.size() - 1);
        return prevState.workflow().phase().isTerminal()
                && last.resultingState().equals(prevState)
                && ("humanApprove".equals(last.actionName())
                        || "humanReject".equals(last.actionName())
                        || "operatorAbort".equals(last.actionName()));
    }
}
