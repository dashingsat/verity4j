package com.example.verified.spec;

import io.verity4j.core.annotation.Absorbing;
import io.verity4j.core.annotation.Action;
import io.verity4j.core.annotation.Eventually;
import io.verity4j.core.annotation.EventuallyAlways;
import io.verity4j.core.annotation.Fairness;
import io.verity4j.core.annotation.InitialState;
import io.verity4j.core.annotation.Invariant;
import io.verity4j.core.annotation.LeadsTo;
import io.verity4j.core.annotation.Range;
import io.verity4j.core.annotation.StatePredicate;
import io.verity4j.core.annotation.StepInvariant;
import io.verity4j.core.annotation.VerifiedWorkflow;
import io.verity4j.core.effect.StepResult;
import java.util.HashSet;
import java.util.Set;

/**
 * Pure workflow-observable formal specification for the AI Agent High-Risk Action Approval
 * workflow. Contains zero hidden external-target oracle fields and emits explicit typed
 * {@link ApprovalEffect} side effects.
 *
 * <p>Closed-world external-target safety proofs (including {@code noDoubleExecution} and
 * belief-to-truth convergence) are verified by {@link AgentActionSystemSpec}, which composes
 * this spec directly with {@link ExternalState}.
 */
@VerifiedWorkflow(name = "AgentActionApproval")
@LeadsTo(from = "abortPending", to = "abortSettled", description = "Once aborted in flight, workflow settles into Aborted or RolledBack")
public final class AgentActionSpec {

    static final int QUORUM = 2;
    static final int MAX_VERSION = 2;
    static final int MAX_ATTEMPTS = 2;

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
                    0,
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
                s.executedVersion(),
                s.attempts());
        return StepResult.of(next, "agent amended plan to v" + nextVersion);
    }

    @Action(fairness = Fairness.WEAK)
    public StepResult<ApprovalState, ApprovalEffect> escalationTimerFired(ApprovalState s) {
        if (s.phase() != WorkflowPhase.PendingReview) {
            return StepResult.disabled();
        }
        ApprovalState next = new ApprovalState(
                WorkflowPhase.Escalated,
                s.version(),
                s.approvals(),
                s.abortRequested(),
                s.executedVersion(),
                s.attempts());
        return StepResult.of(next, "escalation timer fired");
    }

    @Action(fairness = Fairness.WEAK)
    public StepResult<ApprovalState, ApprovalEffect> expiryTimerFired(ApprovalState s) {
        if (s.phase() != WorkflowPhase.Escalated) {
            return StepResult.disabled();
        }
        ApprovalState next = new ApprovalState(
                WorkflowPhase.Expired,
                s.version(),
                s.approvals(),
                s.abortRequested(),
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
                s.executedVersion(),
                s.attempts());
        return StepResult.of(next, "abort requested during " + s.phase());
    }

    @Action(fairness = Fairness.WEAK, fairGroup = "execute")
    public StepResult<ApprovalState, ApprovalEffect> toolSucceeded(ApprovalState s) {
        if (s.phase() != WorkflowPhase.Executing) {
            return StepResult.disabled();
        }
        if (s.abortRequested()) {
            ApprovalState next = new ApprovalState(
                    WorkflowPhase.Compensating,
                    s.version(),
                    s.approvals(),
                    true,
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
                s.version(),
                s.attempts());
        return StepResult.of(next, "tool succeeded");
    }

    @Action(fairness = Fairness.WEAK, fairGroup = "execute")
    public StepResult<ApprovalState, ApprovalEffect> toolFailedCleanly(ApprovalState s) {
        if (s.phase() != WorkflowPhase.Executing) {
            return StepResult.disabled();
        }
        WorkflowPhase nextPhase = s.abortRequested() ? WorkflowPhase.Aborted : WorkflowPhase.Failed;
        ApprovalState next = new ApprovalState(
                nextPhase,
                s.version(),
                s.approvals(),
                s.abortRequested(),
                0,
                s.attempts());
        return StepResult.of(
                next,
                s.abortRequested()
                        ? "tool failed cleanly with abort requested; aborted"
                        : "tool failed cleanly");
    }

    @Action(fairness = Fairness.WEAK, fairGroup = "execute")
    public StepResult<ApprovalState, ApprovalEffect> toolTimedOut(ApprovalState s) {
        if (s.phase() != WorkflowPhase.Executing) {
            return StepResult.disabled();
        }
        ApprovalState next = new ApprovalState(
                WorkflowPhase.Reconciling,
                s.version(),
                s.approvals(),
                s.abortRequested(),
                0,
                s.attempts());
        return StepResult.of(
                next,
                new ApprovalEffect.ProbeToolStatus(s.version()),
                "tool timed out ambiguously; probing external state");
    }

    @Action(fairness = Fairness.WEAK, fairGroup = "reconcile")
    public StepResult<ApprovalState, ApprovalEffect> probeConfirmedApplied(ApprovalState s) {
        if (s.phase() != WorkflowPhase.Reconciling) {
            return StepResult.disabled();
        }
        if (s.abortRequested()) {
            ApprovalState next = new ApprovalState(
                    WorkflowPhase.Compensating,
                    s.version(),
                    s.approvals(),
                    true,
                    s.version(),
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
                s.version(),
                s.attempts());
        return StepResult.of(next, "probe confirmed applied; completed");
    }

    @Action(fairness = Fairness.WEAK, fairGroup = "reconcile")
    public StepResult<ApprovalState, ApprovalEffect> probeConfirmedNotApplied(ApprovalState s) {
        if (s.phase() != WorkflowPhase.Reconciling) {
            return StepResult.disabled();
        }
        if (s.abortRequested()) {
            ApprovalState next = new ApprovalState(
                    WorkflowPhase.Aborted,
                    s.version(),
                    s.approvals(),
                    true,
                    0,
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
                    0,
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
                0,
                s.attempts());
        return StepResult.of(next, "probe confirmed not applied and retry budget exhausted; failed");
    }

    @Action(fairness = Fairness.WEAK)
    public StepResult<ApprovalState, ApprovalEffect> compensationSucceeded(ApprovalState s) {
        if (s.phase() != WorkflowPhase.Compensating) {
            return StepResult.disabled();
        }
        ApprovalState next = new ApprovalState(
                WorkflowPhase.RolledBack,
                s.version(),
                s.approvals(),
                s.abortRequested(),
                s.executedVersion(),
                s.attempts());
        return StepResult.of(next, "compensation succeeded; rolled back");
    }

    @Invariant("No execution without distinct quorum on current version")
    public boolean noExecutionWithoutCurrentQuorum(ApprovalState s) {
        WorkflowPhase phase = s.phase();
        boolean executionStarted = phase.isActiveExecutionPhase()
                || phase == WorkflowPhase.Completed
                || phase == WorkflowPhase.RolledBack
                || phase == WorkflowPhase.Failed
                || s.attempts() > 0
                || s.executedVersion() > 0;
        if (executionStarted && s.approvals().size() < QUORUM) {
            return false;
        }
        if (phase == WorkflowPhase.PendingReview
                || phase == WorkflowPhase.Escalated
                || phase == WorkflowPhase.Rejected
                || phase == WorkflowPhase.Expired) {
            if (s.attempts() != 0 || s.executedVersion() != 0) {
                return false;
            }
        }
        if (phase == WorkflowPhase.Completed
                || phase == WorkflowPhase.Compensating
                || phase == WorkflowPhase.RolledBack) {
            return s.executedVersion() == s.version() && s.attempts() >= 1;
        }
        return s.executedVersion() == 0;
    }

    @Invariant("Execution attempts remain within configured retry budget")
    public boolean attemptsWithinBudget(ApprovalState s) {
        return s.attempts() >= 0 && s.attempts() <= MAX_ATTEMPTS;
    }

    @Invariant("Completed state cannot have abortRequested=true")
    public boolean abortRespected(ApprovalState s) {
        return !(s.phase() == WorkflowPhase.Completed && s.abortRequested());
    }

    @StepInvariant("Plan version never decreases")
    public boolean versionNeverDecreases(ApprovalState prev, ApprovalState next) {
        return next.version() >= prev.version();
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
}
