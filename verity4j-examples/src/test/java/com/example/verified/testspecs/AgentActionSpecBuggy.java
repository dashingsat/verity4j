package com.example.verified.testspecs;

import com.example.verified.spec.ApprovalEffect;
import com.example.verified.spec.ExternalState;
import com.example.verified.spec.Reviewer;
import com.example.verified.spec.WorkflowPhase;
import io.verity4j.core.annotation.Action;
import io.verity4j.core.annotation.InitialState;
import io.verity4j.core.annotation.Invariant;
import io.verity4j.core.annotation.Range;
import io.verity4j.core.annotation.VerifiedWorkflow;
import io.verity4j.core.effect.StepResult;
import java.util.HashSet;
import java.util.Objects;
import java.util.Set;

/**
 * Intentionally buggy naive specification demonstrating two classic HITL bugs
 * caught immediately by JavaModelChecker:
 *   - Bug 1: Integer approval counter instead of distinct reviewer Set (breaks idempotence & quorum).
 *   - Bug 2: Operator abort jumps straight to Aborted during Executing without reconciling external state.
 */
@VerifiedWorkflow(name = "AgentActionApprovalBuggy")
public final class AgentActionSpecBuggy {

    private static final int QUORUM = 2;
    private static final int MAX_VERSION = 2;

    public record BuggyState(
            WorkflowPhase phase,
            int version,
            int approvalCount,
            Set<Reviewer> distinctApprovers,
            ExternalState externalState,
            int executedVersion) {

        public BuggyState {
            Objects.requireNonNull(phase, "phase");
            Objects.requireNonNull(externalState, "externalState");
            distinctApprovers = distinctApprovers == null ? Set.of() : Set.copyOf(distinctApprovers);
        }
    }

    @InitialState
    public BuggyState initialState() {
        return new BuggyState(
                WorkflowPhase.PendingReview,
                1,
                0,
                Set.of(),
                ExternalState.NotApplied,
                0);
    }

    @Action(idempotent = true)
    public StepResult<BuggyState, ApprovalEffect> humanApprove(
            BuggyState s, Reviewer reviewer, @Range(min = 1, max = 2) int planVersion) {
        if (!s.phase().isReviewPhase()
                || planVersion != s.version()
                || reviewer == null
                || !reviewer.isEligible(s.phase())) {
            return StepResult.noOp(s, "ignored");
        }

        // BUG 1: Naive integer counter increment without reviewer deduplication
        int nextCount = s.approvalCount() + 1;
        Set<Reviewer> nextDistinct = new HashSet<>(s.distinctApprovers());
        nextDistinct.add(reviewer);
        Set<Reviewer> immutableDistinct = Set.copyOf(nextDistinct);

        if (nextCount >= QUORUM) {
            BuggyState next = new BuggyState(
                    WorkflowPhase.Executing,
                    s.version(),
                    nextCount,
                    immutableDistinct,
                    s.externalState(),
                    s.version());
            return StepResult.of(
                    next,
                    new ApprovalEffect.ExecuteTool(s.version(), 1),
                    "naive quorum reached");
        }

        BuggyState next = new BuggyState(
                s.phase(),
                s.version(),
                nextCount,
                immutableDistinct,
                s.externalState(),
                s.executedVersion());
        return StepResult.of(next, "naive approval counted");
    }

    @Action
    public StepResult<BuggyState, ApprovalEffect> humanReject(
            BuggyState s, Reviewer reviewer, @Range(min = 1, max = 2) int planVersion) {
        if (!s.phase().isReviewPhase()
                || planVersion != s.version()
                || reviewer == null
                || !reviewer.isEligible(s.phase())) {
            return StepResult.noOp(s, "ignored");
        }
        BuggyState next = new BuggyState(
                WorkflowPhase.Rejected,
                s.version(),
                s.approvalCount(),
                s.distinctApprovers(),
                s.externalState(),
                s.executedVersion());
        return StepResult.of(next, "rejected");
    }

    @Action
    public StepResult<BuggyState, ApprovalEffect> agentAmendPlan(BuggyState s) {
        if (!s.phase().isReviewPhase() || s.version() >= MAX_VERSION) {
            return StepResult.disabled();
        }
        BuggyState next = new BuggyState(
                WorkflowPhase.PendingReview,
                s.version() + 1,
                0,
                Set.of(),
                s.externalState(),
                s.executedVersion());
        return StepResult.of(next, "amended plan");
    }

    @Action
    public StepResult<BuggyState, ApprovalEffect> escalationTimerFired(BuggyState s) {
        if (s.phase() != WorkflowPhase.PendingReview) {
            return StepResult.disabled();
        }
        BuggyState next = new BuggyState(
                WorkflowPhase.Escalated,
                s.version(),
                s.approvalCount(),
                s.distinctApprovers(),
                s.externalState(),
                s.executedVersion());
        return StepResult.of(next, "escalated");
    }

    @Action
    public StepResult<BuggyState, ApprovalEffect> expiryTimerFired(BuggyState s) {
        if (s.phase() != WorkflowPhase.Escalated) {
            return StepResult.disabled();
        }
        BuggyState next = new BuggyState(
                WorkflowPhase.Expired,
                s.version(),
                s.approvalCount(),
                s.distinctApprovers(),
                s.externalState(),
                s.executedVersion());
        return StepResult.of(next, "expired");
    }

    @Action
    public StepResult<BuggyState, ApprovalEffect> operatorAbort(BuggyState s) {
        if (s.phase().isTerminal()) {
            return StepResult.noOp(s, "already terminal");
        }
        // BUG 2: Naive abort jumps directly to Aborted even during Executing after side effect applied
        BuggyState next = new BuggyState(
                WorkflowPhase.Aborted,
                s.version(),
                s.approvalCount(),
                s.distinctApprovers(),
                s.externalState(),
                s.executedVersion());
        return StepResult.of(next, "naive immediate abort");
    }

    @Action
    public StepResult<BuggyState, ApprovalEffect> toolSucceeded(BuggyState s) {
        if (s.phase() != WorkflowPhase.Executing) {
            return StepResult.disabled();
        }
        BuggyState next = new BuggyState(
                WorkflowPhase.Completed,
                s.version(),
                s.approvalCount(),
                s.distinctApprovers(),
                ExternalState.Applied,
                s.version());
        return StepResult.of(next, "tool succeeded");
    }

    @Action
    public StepResult<BuggyState, ApprovalEffect> toolTimedOutAfterApply(BuggyState s) {
        if (s.phase() != WorkflowPhase.Executing || s.externalState() != ExternalState.NotApplied) {
            return StepResult.disabled();
        }
        BuggyState next = new BuggyState(
                WorkflowPhase.Executing,
                s.version(),
                s.approvalCount(),
                s.distinctApprovers(),
                ExternalState.Applied,
                s.version());
        return StepResult.of(next, "tool timed out after applying external side effect");
    }

    @Action
    public StepResult<BuggyState, ApprovalEffect> toolFailedCleanly(BuggyState s) {
        if (s.phase() != WorkflowPhase.Executing || s.externalState() != ExternalState.NotApplied) {
            return StepResult.disabled();
        }
        BuggyState next = new BuggyState(
                WorkflowPhase.Failed,
                s.version(),
                s.approvalCount(),
                s.distinctApprovers(),
                ExternalState.NotApplied,
                s.executedVersion());
        return StepResult.of(next, "tool failed cleanly");
    }

    @Invariant("No execution without distinct quorum")
    public boolean noExecutionWithoutDistinctQuorum(BuggyState s) {
        if (s.phase() == WorkflowPhase.Executing || s.phase() == WorkflowPhase.Completed) {
            return s.distinctApprovers().size() >= QUORUM;
        }
        return true;
    }

    @Invariant("Aborted state must not leak an applied external side effect")
    public boolean externalConsistency(BuggyState s) {
        if (s.phase() == WorkflowPhase.Aborted) {
            return s.externalState() == ExternalState.NotApplied;
        }
        return true;
    }
}
