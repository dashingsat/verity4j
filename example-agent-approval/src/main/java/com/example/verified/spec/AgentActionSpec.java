package com.example.verified.spec;

import io.verifiedworkflow.core.annotation.Absorbing;
import io.verifiedworkflow.core.annotation.Action;
import io.verifiedworkflow.core.annotation.Eventually;
import io.verifiedworkflow.core.annotation.EventuallyAlways;
import io.verifiedworkflow.core.annotation.Goal;
import io.verifiedworkflow.core.annotation.InitialState;
import io.verifiedworkflow.core.annotation.Invariant;
import io.verifiedworkflow.core.annotation.LeadsTo;
import io.verifiedworkflow.core.annotation.Range;
import io.verifiedworkflow.core.annotation.StatePredicate;
import io.verifiedworkflow.core.annotation.StepInvariant;
import io.verifiedworkflow.core.annotation.VerifiedWorkflow;
import io.verifiedworkflow.core.effect.StepResult;
import io.verifiedworkflow.core.engine.ExecutionTrace;
import io.verifiedworkflow.core.engine.TraceStep;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

@VerifiedWorkflow(name = "AgentActionApproval")
@LeadsTo(from = "abortPending", to = "abortSettled", description = "Once aborted in flight, workflow settles into Aborted or RolledBack")
public final class AgentActionSpec {

    private static final int QUORUM = 2;
    private static final int MAX_VERSION = 2;
    private static final int MAX_ATTEMPTS = 2;

    @InitialState
    public ApprovalState initialState() {
        return ApprovalState.initial();
    }

    @Action(idempotent = true)
    public StepResult<ApprovalState, ApprovalEffect> humanApprove(
            ApprovalState s, Reviewer reviewer, @Range(min = 1, max = 2) int planVersion) {
        if (!s.phase().isReviewPhase()) {
            return StepResult.noOp(s, "ignored: not in review phase");
        }
        if (planVersion != s.version()) {
            return StepResult.noOp(s, "ignored: stale or mismatched plan version");
        }
        if (reviewer == null || !reviewer.isEligible(s.phase())) {
            return StepResult.noOp(s, "ignored: reviewer not eligible in " + s.phase());
        }
        if (s.approvals().contains(reviewer)) {
            return StepResult.noOp(s, "ignored: duplicate approval from " + reviewer);
        }

        Set<Reviewer> nextApprovals = new HashSet<>(s.approvals());
        nextApprovals.add(reviewer);
        Set<Reviewer> immutableApprovals = Set.copyOf(nextApprovals);

        if (immutableApprovals.size() >= QUORUM) {
            ApprovalState next = new ApprovalState(
                    WorkflowPhase.Executing,
                    s.version(),
                    immutableApprovals,
                    s.abortRequested(),
                    s.externalState(),
                    s.version(),
                    1);
            return StepResult.of(
                    next,
                    new ApprovalEffect.ExecuteTool(s.version(), 1),
                    "quorum reached by " + reviewer + "; starting execution");
        }

        ApprovalState next = new ApprovalState(
                s.phase(),
                s.version(),
                immutableApprovals,
                s.abortRequested(),
                s.externalState(),
                s.executedVersion(),
                s.attempts());
        return StepResult.of(next, "approval recorded from " + reviewer);
    }

    @Action(idempotent = true)
    public StepResult<ApprovalState, ApprovalEffect> humanReject(
            ApprovalState s, Reviewer reviewer, @Range(min = 1, max = 2) int planVersion) {
        if (!s.phase().isReviewPhase()) {
            return StepResult.noOp(s, "ignored: not in review phase");
        }
        if (planVersion != s.version()) {
            return StepResult.noOp(s, "ignored: stale or mismatched plan version");
        }
        if (reviewer == null || !reviewer.isEligible(s.phase())) {
            return StepResult.noOp(s, "ignored: reviewer not eligible in " + s.phase());
        }

        ApprovalState next = new ApprovalState(
                WorkflowPhase.Rejected,
                s.version(),
                s.approvals(),
                s.abortRequested(),
                s.externalState(),
                s.executedVersion(),
                s.attempts());
        return StepResult.of(next, "plan rejected by " + reviewer);
    }

    @Action
    public StepResult<ApprovalState, ApprovalEffect> agentAmendPlan(ApprovalState s) {
        if (!s.phase().isReviewPhase() || s.version() >= MAX_VERSION) {
            return StepResult.disabled();
        }
        int nextVersion = s.version() + 1;
        ApprovalState next = new ApprovalState(
                WorkflowPhase.PendingReview,
                nextVersion,
                Set.of(),
                s.abortRequested(),
                s.externalState(),
                s.executedVersion(),
                s.attempts());
        return StepResult.of(next, "agent amended plan to v" + nextVersion);
    }

    @Action(fair = true)
    public StepResult<ApprovalState, ApprovalEffect> escalationTimerFired(ApprovalState s) {
        if (s.phase() != WorkflowPhase.PendingReview) {
            return StepResult.disabled();
        }
        ApprovalState next = new ApprovalState(
                WorkflowPhase.Escalated,
                s.version(),
                s.approvals(),
                s.abortRequested(),
                s.externalState(),
                s.executedVersion(),
                s.attempts());
        return StepResult.of(next, "escalation timer fired");
    }

    @Action(fair = true)
    public StepResult<ApprovalState, ApprovalEffect> expiryTimerFired(ApprovalState s) {
        if (s.phase() != WorkflowPhase.Escalated) {
            return StepResult.disabled();
        }
        ApprovalState next = new ApprovalState(
                WorkflowPhase.Expired,
                s.version(),
                s.approvals(),
                s.abortRequested(),
                s.externalState(),
                s.executedVersion(),
                s.attempts());
        return StepResult.of(next, "expiry timer fired");
    }

    @Action(idempotent = true)
    public StepResult<ApprovalState, ApprovalEffect> operatorAbort(ApprovalState s) {
        if (s.phase().isTerminal()) {
            return StepResult.noOp(s, "ignored: workflow already terminal");
        }
        if (s.phase().isReviewPhase()) {
            ApprovalState next = new ApprovalState(
                    WorkflowPhase.Aborted,
                    s.version(),
                    s.approvals(),
                    true,
                    s.externalState(),
                    s.executedVersion(),
                    s.attempts());
            return StepResult.of(next, "aborted during review");
        }
        if (s.abortRequested()) {
            return StepResult.noOp(s, "abort already requested");
        }
        ApprovalState next = new ApprovalState(
                s.phase(),
                s.version(),
                s.approvals(),
                true,
                s.externalState(),
                s.executedVersion(),
                s.attempts());
        return StepResult.of(next, "abort requested during " + s.phase());
    }

    @Action(fair = true, fairGroup = "execute")
    public StepResult<ApprovalState, ApprovalEffect> toolSucceeded(ApprovalState s) {
        if (s.phase() != WorkflowPhase.Executing || s.externalState() != ExternalState.NotApplied) {
            return StepResult.disabled();
        }
        if (s.abortRequested()) {
            ApprovalState next = new ApprovalState(
                    WorkflowPhase.Compensating,
                    s.version(),
                    s.approvals(),
                    true,
                    ExternalState.Applied,
                    s.version(),
                    s.attempts());
            return StepResult.of(
                    next,
                    new ApprovalEffect.CompensateTool(s.version()),
                    "tool succeeded while abort requested; compensating");
        }
        ApprovalState next = new ApprovalState(
                WorkflowPhase.Completed,
                s.version(),
                s.approvals(),
                false,
                ExternalState.Applied,
                s.version(),
                s.attempts());
        return StepResult.of(next, "tool succeeded");
    }

    @Action(fair = true, fairGroup = "execute")
    public StepResult<ApprovalState, ApprovalEffect> toolFailedCleanly(ApprovalState s) {
        if (s.phase() != WorkflowPhase.Executing || s.externalState() != ExternalState.NotApplied) {
            return StepResult.disabled();
        }
        WorkflowPhase nextPhase = s.abortRequested() ? WorkflowPhase.Aborted : WorkflowPhase.Failed;
        ApprovalState next = new ApprovalState(
                nextPhase,
                s.version(),
                s.approvals(),
                s.abortRequested(),
                ExternalState.NotApplied,
                s.executedVersion(),
                s.attempts());
        return StepResult.of(
                next,
                s.abortRequested()
                        ? "tool failed cleanly with abort requested; aborted"
                        : "tool failed cleanly");
    }

    @Action(fair = true, fairGroup = "execute")
    public StepResult<ApprovalState, ApprovalEffect> toolTimedOutAfterApply(ApprovalState s) {
        if (s.phase() != WorkflowPhase.Executing || s.externalState() != ExternalState.NotApplied) {
            return StepResult.disabled();
        }
        ApprovalState next = new ApprovalState(
                WorkflowPhase.Reconciling,
                s.version(),
                s.approvals(),
                s.abortRequested(),
                ExternalState.Applied,
                s.version(),
                s.attempts());
        return StepResult.of(
                next,
                new ApprovalEffect.ProbeToolStatus(s.version()),
                "tool timed out after apply; probing external state");
    }

    @Action(fair = true, fairGroup = "execute")
    public StepResult<ApprovalState, ApprovalEffect> toolTimedOutBeforeApply(ApprovalState s) {
        if (s.phase() != WorkflowPhase.Executing || s.externalState() != ExternalState.NotApplied) {
            return StepResult.disabled();
        }
        ApprovalState next = new ApprovalState(
                WorkflowPhase.Reconciling,
                s.version(),
                s.approvals(),
                s.abortRequested(),
                ExternalState.NotApplied,
                s.executedVersion(),
                s.attempts());
        return StepResult.of(
                next,
                new ApprovalEffect.ProbeToolStatus(s.version()),
                "tool timed out before apply; probing external state");
    }

    @Action(fair = true, fairGroup = "reconcile")
    public StepResult<ApprovalState, ApprovalEffect> probeConfirmedApplied(ApprovalState s) {
        if (s.phase() != WorkflowPhase.Reconciling || s.externalState() != ExternalState.Applied) {
            return StepResult.disabled();
        }
        if (s.abortRequested()) {
            ApprovalState next = new ApprovalState(
                    WorkflowPhase.Compensating,
                    s.version(),
                    s.approvals(),
                    true,
                    ExternalState.Applied,
                    s.executedVersion(),
                    s.attempts());
            return StepResult.of(
                    next,
                    new ApprovalEffect.CompensateTool(s.version()),
                    "probe confirmed applied with abort requested; compensating");
        }
        ApprovalState next = new ApprovalState(
                WorkflowPhase.Completed,
                s.version(),
                s.approvals(),
                false,
                ExternalState.Applied,
                s.executedVersion(),
                s.attempts());
        return StepResult.of(next, "probe confirmed applied; completed");
    }

    @Action(fair = true, fairGroup = "reconcile")
    public StepResult<ApprovalState, ApprovalEffect> probeConfirmedNotApplied(ApprovalState s) {
        if (s.phase() != WorkflowPhase.Reconciling || s.externalState() != ExternalState.NotApplied) {
            return StepResult.disabled();
        }
        if (s.abortRequested()) {
            ApprovalState next = new ApprovalState(
                    WorkflowPhase.Aborted,
                    s.version(),
                    s.approvals(),
                    true,
                    ExternalState.NotApplied,
                    s.executedVersion(),
                    s.attempts());
            return StepResult.of(next, "probe confirmed not applied with abort requested; aborted");
        }
        if (s.attempts() < MAX_ATTEMPTS) {
            int nextAttempt = s.attempts() + 1;
            ApprovalState next = new ApprovalState(
                    WorkflowPhase.Executing,
                    s.version(),
                    s.approvals(),
                    false,
                    ExternalState.NotApplied,
                    s.executedVersion(),
                    nextAttempt);
            return StepResult.of(
                    next,
                    new ApprovalEffect.ExecuteTool(s.version(), nextAttempt),
                    "probe confirmed not applied; retrying execution attempt " + nextAttempt);
        }
        ApprovalState next = new ApprovalState(
                WorkflowPhase.Failed,
                s.version(),
                s.approvals(),
                false,
                ExternalState.NotApplied,
                s.executedVersion(),
                s.attempts());
        return StepResult.of(next, "probe confirmed not applied and retry budget exhausted; failed");
    }

    @Action(fair = true)
    public StepResult<ApprovalState, ApprovalEffect> compensationSucceeded(ApprovalState s) {
        if (s.phase() != WorkflowPhase.Compensating || s.externalState() != ExternalState.Applied) {
            return StepResult.disabled();
        }
        ApprovalState next = new ApprovalState(
                WorkflowPhase.RolledBack,
                s.version(),
                s.approvals(),
                s.abortRequested(),
                ExternalState.RolledBack,
                s.executedVersion(),
                s.attempts());
        return StepResult.of(next, "compensation succeeded; rolled back");
    }

    @Invariant("No execution without distinct quorum on current version")
    public boolean noExecutionWithoutCurrentQuorum(ApprovalState s) {
        boolean executionStarted = s.phase().isActiveExecutionPhase()
                || s.phase() == WorkflowPhase.Completed
                || s.phase() == WorkflowPhase.RolledBack
                || s.phase() == WorkflowPhase.Failed
                || s.executedVersion() > 0;
        if (executionStarted) {
            return s.approvals().size() >= QUORUM && s.executedVersion() == s.version();
        }
        return true;
    }

    @Invariant("Never re-enter Executing once external target is Applied")
    public boolean noDoubleExecution(ApprovalState s) {
        if (s.attempts() > MAX_ATTEMPTS) {
            return false;
        }
        return !(s.phase() == WorkflowPhase.Executing && s.externalState() != ExternalState.NotApplied);
    }

    @Invariant("Workflow state matches external target ground truth")
    public boolean externalConsistency(ApprovalState s) {
        return switch (s.phase()) {
            case PendingReview, Escalated, Rejected, Expired, Failed, Aborted, Executing ->
                    s.externalState() == ExternalState.NotApplied;
            case Completed, Compensating -> s.externalState() == ExternalState.Applied;
            case RolledBack -> s.externalState() == ExternalState.RolledBack;
            case Reconciling ->
                    s.externalState() == ExternalState.NotApplied
                            || s.externalState() == ExternalState.Applied;
        };
    }

    @Invariant("Completed state cannot have abortRequested=true")
    public boolean abortRespected(ApprovalState s) {
        return !(s.phase() == WorkflowPhase.Completed && s.abortRequested());
    }

    @StepInvariant("Plan version never decreases")
    public boolean versionNeverDecreases(ApprovalState prev, ApprovalState next) {
        return next.version() >= prev.version();
    }

    @StepInvariant("External state never regresses from RolledBack")
    public boolean externalStateNeverRegressesFromRolledBack(ApprovalState prev, ApprovalState next) {
        return prev.externalState() != ExternalState.RolledBack
                || next.externalState() == ExternalState.RolledBack;
    }

    @Absorbing("Terminal states are absorbing")
    public boolean isTerminal(ApprovalState s) {
        return s.phase().isTerminal();
    }

    @Eventually("Workflow always reaches a valid terminal state")
    public boolean alwaysTerminates(ApprovalState s) {
        return s.phase().isTerminal();
    }

    @EventuallyAlways("Workflow eventually stabilizes in a terminal phase")
    public boolean eventuallyAlwaysTerminal(ApprovalState s) {
        return s.phase().isTerminal();
    }

    @StatePredicate("abortPending")
    public boolean abortPending(ApprovalState s) {
        return s.abortRequested() && !s.phase().isTerminal();
    }

    @StatePredicate("abortSettled")
    public boolean abortSettled(ApprovalState s) {
        return s.phase() == WorkflowPhase.Aborted || s.phase() == WorkflowPhase.RolledBack;
    }

    @Goal("happy_path")
    public boolean goalHappyPath(ExecutionTrace<ApprovalState> trace) {
        ApprovalState end = trace.finalState();
        return end.phase() == WorkflowPhase.Completed
                && end.externalState() == ExternalState.Applied
                && end.version() == 1
                && end.attempts() == 1
                && !trace.hasAction("escalationTimerFired")
                && !trace.hasAction("toolTimedOutAfterApply")
                && !trace.hasAction("toolTimedOutBeforeApply");
    }

    @Goal("duplicate_approval_idempotent")
    public boolean goalDuplicateApprovalIdempotent(ExecutionTrace<ApprovalState> trace) {
        List<TraceStep<ApprovalState>> steps = trace.steps();
        if (steps.size() < 2) {
            return false;
        }
        TraceStep<ApprovalState> last = steps.get(steps.size() - 1);
        ApprovalState prevState = steps.get(steps.size() - 2).resultingState();
        return "humanApprove".equals(last.actionName())
                && prevState.phase().isReviewPhase()
                && last.args().size() == 2
                && last.args().get(0) instanceof Reviewer reviewer
                && prevState.approvals().contains(reviewer)
                && Integer.valueOf(prevState.version()).equals(last.args().get(1))
                && last.resultingState().equals(prevState);
    }

    @Goal("stale_approval_after_agent_amend")
    public boolean goalStaleApprovalAfterAgentAmend(ExecutionTrace<ApprovalState> trace) {
        List<TraceStep<ApprovalState>> steps = trace.steps();
        if (!trace.hasAction("agentAmendPlan") || steps.size() < 2) {
            return false;
        }
        TraceStep<ApprovalState> last = steps.get(steps.size() - 1);
        ApprovalState prevState = steps.get(steps.size() - 2).resultingState();
        return "humanApprove".equals(last.actionName())
                && prevState.phase().isReviewPhase()
                && prevState.version() == 2
                && last.args().size() == 2
                && last.args().get(0) instanceof Reviewer reviewer
                && reviewer.isEligible(prevState.phase())
                && Integer.valueOf(1).equals(last.args().get(1))
                && last.resultingState().equals(prevState);
    }

    @Goal("escalation_quorum")
    public boolean goalEscalationQuorum(ExecutionTrace<ApprovalState> trace) {
        ApprovalState end = trace.finalState();
        return trace.hasAction("escalationTimerFired")
                && trace.hasAction("humanApprove")
                && end.phase() == WorkflowPhase.Completed
                && end.approvals().contains(Reviewer.SEC_ONCALL);
    }

    @Goal("escalation_then_expiry")
    public boolean goalEscalationThenExpiry(ExecutionTrace<ApprovalState> trace) {
        return trace.hasAction("escalationTimerFired")
                && trace.hasAction("expiryTimerFired")
                && trace.finalState().phase() == WorkflowPhase.Expired;
    }

    @Goal("human_rejection")
    public boolean goalHumanRejection(ExecutionTrace<ApprovalState> trace) {
        return trace.hasAction("humanReject")
                && trace.finalState().phase() == WorkflowPhase.Rejected;
    }

    @Goal("ambiguous_timeout_retry_success")
    public boolean goalAmbiguousTimeoutRetrySuccess(ExecutionTrace<ApprovalState> trace) {
        ApprovalState end = trace.finalState();
        return trace.hasAction("toolTimedOutBeforeApply")
                && trace.hasAction("probeConfirmedNotApplied")
                && end.phase() == WorkflowPhase.Completed
                && end.attempts() == 2;
    }

    @Goal("ambiguous_timeout_already_applied")
    public boolean goalAmbiguousTimeoutAlreadyApplied(ExecutionTrace<ApprovalState> trace) {
        return trace.hasAction("toolTimedOutAfterApply")
                && trace.hasAction("probeConfirmedApplied")
                && trace.finalState().phase() == WorkflowPhase.Completed;
    }

    @Goal("abort_during_ambiguous_timeout_rollback")
    public boolean goalAbortDuringAmbiguousTimeoutRollback(ExecutionTrace<ApprovalState> trace) {
        ApprovalState end = trace.finalState();
        return trace.hasAction("operatorAbort")
                && trace.hasAction("compensationSucceeded")
                && end.phase() == WorkflowPhase.RolledBack
                && end.externalState() == ExternalState.RolledBack;
    }

    @Goal("abort_during_unapplied_timeout_no_rollback")
    public boolean goalAbortDuringUnappliedTimeoutNoRollback(ExecutionTrace<ApprovalState> trace) {
        ApprovalState end = trace.finalState();
        return trace.hasAction("operatorAbort")
                && trace.hasAction("toolTimedOutBeforeApply")
                && trace.hasAction("probeConfirmedNotApplied")
                && !trace.hasAction("compensationSucceeded")
                && end.phase() == WorkflowPhase.Aborted
                && end.externalState() == ExternalState.NotApplied;
    }

    @Goal("post_terminal_signal_ignored")
    public boolean goalPostTerminalSignalIgnored(ExecutionTrace<ApprovalState> trace) {
        List<TraceStep<ApprovalState>> steps = trace.steps();
        if (steps.size() < 2) {
            return false;
        }
        ApprovalState prevState = steps.get(steps.size() - 2).resultingState();
        TraceStep<ApprovalState> last = steps.get(steps.size() - 1);
        return prevState.phase().isTerminal()
                && last.resultingState().equals(prevState)
                && ("humanApprove".equals(last.actionName())
                        || "humanReject".equals(last.actionName())
                        || "operatorAbort".equals(last.actionName()));
    }
}
