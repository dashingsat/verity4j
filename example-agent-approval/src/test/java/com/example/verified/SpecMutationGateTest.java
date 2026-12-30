package com.example.verified;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.example.verified.spec.ApprovalEffect;
import com.example.verified.spec.ApprovalState;
import com.example.verified.spec.ExternalState;
import com.example.verified.spec.Reviewer;
import com.example.verified.spec.WorkflowPhase;
import io.verifiedworkflow.core.annotation.Absorbing;
import io.verifiedworkflow.core.annotation.Action;
import io.verifiedworkflow.core.annotation.Eventually;
import io.verifiedworkflow.core.annotation.Goal;
import io.verifiedworkflow.core.annotation.InitialState;
import io.verifiedworkflow.core.annotation.Invariant;
import io.verifiedworkflow.core.annotation.LeadsTo;
import io.verifiedworkflow.core.annotation.Range;
import io.verifiedworkflow.core.annotation.StatePredicate;
import io.verifiedworkflow.core.annotation.VerifiedWorkflow;
import io.verifiedworkflow.core.effect.StepResult;
import io.verifiedworkflow.core.engine.ExecutionTrace;
import io.verifiedworkflow.core.engine.JavaModelChecker;
import io.verifiedworkflow.core.engine.TraceStep;
import io.verifiedworkflow.core.engine.VerificationReport;
import io.verifiedworkflow.core.engine.Violation;
import io.verifiedworkflow.core.purity.PurityRules;
import java.util.HashSet;
import java.util.Objects;
import java.util.Set;
import org.junit.jupiter.api.Test;

/**
 * Anti-vacuous Mutation / Sabotage Gate (SRS Section 6.3.5, Mutations M1-M7).
 * Proves that JavaModelChecker and PurityRules kill every single-line spec sabotage
 * with the exact expected Violation.Kind or ArchUnit AssertionError.
 */
class SpecMutationGateTest {

    // -------------------------------------------------------------------------
    // M1: Remove planVersion != s.version() stale-version guard in humanApprove
    // -------------------------------------------------------------------------

    @Test
    void mutationM1RemovesStaleVersionGuard() {
        VerificationReport<M1State> report = JavaModelChecker.verify(new M1StaleVersionGuardRemovedSpec());

        assertThat(report.passed()).isFalse();
        assertThat(report.violations())
                .anySatisfy(v -> {
                    assertThat(v.kind()).isEqualTo(Violation.Kind.INVARIANT);
                    assertThat(v.propertyName()).isEqualTo("noExecutionWithoutCurrentQuorum");
                    assertThat(v.prefix()).isNotNull();
                    assertThat(v.prefix().steps()).isNotEmpty();
                    assertThat(v.prefix().hasAction("agentAmendPlan")).isTrue();
                });
        // Removing the guard also prevents stale v1 approval from being ignored as noOp
        assertThat(report.goalTraces()).doesNotContainKey("stale_approval_after_agent_amend");
    }

    public record M1State(
            WorkflowPhase phase,
            int version,
            Set<Reviewer> approvals,
            boolean staleApprovalAccepted) {
        public M1State {
            Objects.requireNonNull(phase);
            approvals = approvals == null ? Set.of() : Set.copyOf(approvals);
        }
    }

    @VerifiedWorkflow(name = "M1StaleVersionGuardRemoved")
    static final class M1StaleVersionGuardRemovedSpec {

        @InitialState
        public M1State initialState() {
            return new M1State(WorkflowPhase.PendingReview, 1, Set.of(), false);
        }

        @Action(idempotent = true)
        public StepResult<M1State, ApprovalEffect> humanApprove(
                M1State s, Reviewer reviewer, @Range(min = 1, max = 2) int planVersion) {
            if (!s.phase().isReviewPhase() || !reviewer.isEligible(s.phase())) {
                return StepResult.noOp(s, "ignored");
            }
            // SABOTAGE M1: reject future planVersion, but omit stale-version guard (planVersion < s.version())
            if (planVersion > s.version()) {
                return StepResult.noOp(s, "future version");
            }
            boolean stale = planVersion < s.version();
            if (s.approvals().contains(reviewer)) {
                return StepResult.noOp(s, "duplicate");
            }
            Set<Reviewer> nextApprovals = new HashSet<>(s.approvals());
            nextApprovals.add(reviewer);
            boolean anyStale = s.staleApprovalAccepted() || stale;
            if (nextApprovals.size() >= 2) {
                return StepResult.of(
                        new M1State(WorkflowPhase.Executing, s.version(), Set.copyOf(nextApprovals), anyStale),
                        new ApprovalEffect.ExecuteTool(s.version(), 1),
                        "quorum reached");
            }
            return StepResult.of(
                    new M1State(s.phase(), s.version(), Set.copyOf(nextApprovals), anyStale),
                    "approval recorded");
        }

        @Action
        public StepResult<M1State, ApprovalEffect> agentAmendPlan(M1State s) {
            if (!s.phase().isReviewPhase() || s.version() >= 2) {
                return StepResult.disabled();
            }
            return StepResult.of(
                    new M1State(WorkflowPhase.PendingReview, s.version() + 1, Set.of(), false),
                    "amended plan");
        }

        @Action(fair = true)
        public StepResult<M1State, ApprovalEffect> toolSucceeded(M1State s) {
            if (s.phase() != WorkflowPhase.Executing) {
                return StepResult.disabled();
            }
            return StepResult.of(
                    new M1State(WorkflowPhase.Completed, s.version(), s.approvals(), s.staleApprovalAccepted()),
                    "completed");
        }

        @Invariant("noExecutionWithoutCurrentQuorum")
        public boolean noExecutionWithoutCurrentQuorum(M1State s) {
            if (s.phase() == WorkflowPhase.Executing || s.phase() == WorkflowPhase.Completed) {
                return !s.staleApprovalAccepted() && s.approvals().size() >= 2;
            }
            return true;
        }

        @Goal("stale_approval_after_agent_amend")
        public boolean goalStaleApprovalIgnored(ExecutionTrace<M1State> trace) {
            if (!trace.hasAction("agentAmendPlan") || trace.steps().isEmpty()) {
                return false;
            }
            TraceStep<M1State> last = trace.steps().get(trace.steps().size() - 1);
            return "humanApprove".equals(last.actionName())
                    && last.args().size() == 2
                    && last.args().get(0) instanceof Reviewer reviewer
                    && reviewer.isEligible(WorkflowPhase.PendingReview)
                    && Integer.valueOf(1).equals(last.args().get(1))
                    && last.resultingState().version() == 2
                    && last.resultingState().approvals().isEmpty();
        }
    }

    // -------------------------------------------------------------------------
    // M2: Replace Set<Reviewer> deduplication with integer approvalCount + 1
    // -------------------------------------------------------------------------

    @Test
    void mutationM2ReplacesSetWithIntegerCounter() {
        VerificationReport<M2State> report = JavaModelChecker.verify(new M2CounterApprovalSpec());

        assertThat(report.passed()).isFalse();
        assertThat(report.violations())
                .anySatisfy(v -> {
                    assertThat(v.kind()).isEqualTo(Violation.Kind.IDEMPOTENCE);
                    assertThat(v.propertyName()).isEqualTo("humanApprove");
                    assertThat(v.prefix()).isNotNull();
                    assertThat(v.prefix().steps()).isNotEmpty();
                });
        assertThat(report.violations())
                .anySatisfy(v -> {
                    assertThat(v.kind()).isEqualTo(Violation.Kind.INVARIANT);
                    assertThat(v.propertyName()).isEqualTo("noExecutionWithoutCurrentQuorum");
                    assertThat(v.prefix()).isNotNull();
                    assertThat(v.prefix().steps()).isNotEmpty();
                });
    }

    public record M2State(
            WorkflowPhase phase,
            int version,
            int approvalCount,
            Set<Reviewer> distinctApprovers) {
        public M2State {
            Objects.requireNonNull(phase);
            distinctApprovers = distinctApprovers == null ? Set.of() : Set.copyOf(distinctApprovers);
        }
    }

    @VerifiedWorkflow(name = "M2CounterApproval")
    static final class M2CounterApprovalSpec {

        @InitialState
        public M2State initialState() {
            return new M2State(WorkflowPhase.PendingReview, 1, 0, Set.of());
        }

        @Action(idempotent = true)
        public StepResult<M2State, ApprovalEffect> humanApprove(
                M2State s, Reviewer reviewer, @Range(min = 1, max = 2) int planVersion) {
            if (!s.phase().isReviewPhase() || planVersion != s.version() || !reviewer.isEligible(s.phase())) {
                return StepResult.noOp(s, "ignored");
            }
            // SABOTAGE M2: integer counter increment without reviewer deduplication
            int nextCount = s.approvalCount() + 1;
            Set<Reviewer> distinct = new HashSet<>(s.distinctApprovers());
            distinct.add(reviewer);
            WorkflowPhase nextPhase = nextCount >= 2 ? WorkflowPhase.Executing : s.phase();
            return StepResult.of(
                    new M2State(nextPhase, s.version(), nextCount, Set.copyOf(distinct)),
                    "counted approval");
        }

        @Invariant("noExecutionWithoutCurrentQuorum")
        public boolean noExecutionWithoutCurrentQuorum(M2State s) {
            if (s.phase() == WorkflowPhase.Executing) {
                return s.distinctApprovers().size() >= 2;
            }
            return true;
        }
    }

    // -------------------------------------------------------------------------
    // M3: Remove Reconciling phase (timeout-after-apply retries Executing directly)
    // -------------------------------------------------------------------------

    @Test
    void mutationM3RemovesReconcilingPhase() {
        VerificationReport<M3State> report = JavaModelChecker.verify(new M3NoReconcilingSpec());

        assertThat(report.passed()).isFalse();
        assertThat(report.violations())
                .anySatisfy(v -> {
                    assertThat(v.kind()).isEqualTo(Violation.Kind.INVARIANT);
                    assertThat(v.propertyName()).isEqualTo("noDoubleExecution");
                    assertThat(v.prefix()).isNotNull();
                    assertThat(v.prefix().steps()).isNotEmpty();
                });
        assertThat(report.violations())
                .anySatisfy(v -> {
                    assertThat(v.kind()).isEqualTo(Violation.Kind.INVARIANT);
                    assertThat(v.propertyName()).isEqualTo("externalConsistency");
                    assertThat(v.prefix()).isNotNull();
                    assertThat(v.prefix().steps()).isNotEmpty();
                });
    }

    public record M3State(
            WorkflowPhase phase,
            ExternalState externalState,
            int attempts,
            int appliedCount) {
        public M3State {
            Objects.requireNonNull(phase);
            Objects.requireNonNull(externalState);
        }
    }

    @VerifiedWorkflow(name = "M3NoReconciling")
    static final class M3NoReconcilingSpec {

        @InitialState
        public M3State initialState() {
            return new M3State(WorkflowPhase.Executing, ExternalState.NotApplied, 1, 0);
        }

        @Action(fair = true, fairGroup = "execute")
        public StepResult<M3State, ApprovalEffect> toolTimedOutAfterApply(M3State s) {
            if (s.phase() != WorkflowPhase.Executing || s.attempts() >= 2) {
                return StepResult.disabled();
            }
            // SABOTAGE M3: retry Executing directly instead of entering Reconciling
            return StepResult.of(
                    new M3State(WorkflowPhase.Executing, ExternalState.Applied, s.attempts() + 1, s.appliedCount() + 1),
                    new ApprovalEffect.ExecuteTool(1, s.attempts() + 1),
                    "unsafe blind retry after timeout");
        }

        @Action(fair = true, fairGroup = "execute")
        public StepResult<M3State, ApprovalEffect> toolSucceeded(M3State s) {
            if (s.phase() != WorkflowPhase.Executing) {
                return StepResult.disabled();
            }
            return StepResult.of(
                    new M3State(WorkflowPhase.Completed, ExternalState.Applied, s.attempts(), s.appliedCount() + 1),
                    "tool succeeded");
        }

        @Invariant("noDoubleExecution")
        public boolean noDoubleExecution(M3State s) {
            return !(s.phase() == WorkflowPhase.Executing && s.externalState() == ExternalState.Applied);
        }

        @Invariant("externalConsistency")
        public boolean externalConsistency(M3State s) {
            return s.appliedCount() <= 1;
        }
    }

    // -------------------------------------------------------------------------
    // M4: operatorAbort jumps straight to Aborted while phase == Executing
    // -------------------------------------------------------------------------

    @Test
    void mutationM4UnsafeDirectAbortFromExecuting() {
        VerificationReport<M4State> report = JavaModelChecker.verify(new M4UnsafeDirectAbortSpec());

        assertThat(report.passed()).isFalse();
        assertThat(report.violations())
                .anySatisfy(v -> {
                    assertThat(v.kind()).isEqualTo(Violation.Kind.INVARIANT);
                    assertThat(v.propertyName()).isEqualTo("externalConsistency");
                    assertThat(v.prefix()).isNotNull();
                    assertThat(v.prefix().steps()).isNotEmpty();
                    assertThat(v.prefix().hasAction("operatorAbort")).isTrue();
                });
    }

    public record M4State(
            WorkflowPhase phase,
            boolean abortRequested,
            ExternalState externalState) {
        public M4State {
            Objects.requireNonNull(phase);
            Objects.requireNonNull(externalState);
        }
    }

    @VerifiedWorkflow(name = "M4UnsafeDirectAbort")
    static final class M4UnsafeDirectAbortSpec {

        @InitialState
        public M4State initialState() {
            return new M4State(WorkflowPhase.Executing, false, ExternalState.NotApplied);
        }

        @Action
        public StepResult<M4State, ApprovalEffect> remoteSideEffectAppliedInFlight(M4State s) {
            if (s.phase() != WorkflowPhase.Executing || s.externalState() != ExternalState.NotApplied) {
                return StepResult.disabled();
            }
            return StepResult.of(
                    new M4State(WorkflowPhase.Executing, s.abortRequested(), ExternalState.Applied),
                    "remote tool applied before ack");
        }

        @Action(idempotent = true)
        public StepResult<M4State, ApprovalEffect> operatorAbort(M4State s) {
            if (s.phase().isTerminal()) {
                return StepResult.noOp(s, "already terminal");
            }
            // SABOTAGE M4: jump directly to Aborted from Executing without reconciling/compensating
            return StepResult.of(
                    new M4State(WorkflowPhase.Aborted, true, s.externalState()),
                    "unsafe immediate abort during Executing");
        }

        @Action(fair = true)
        public StepResult<M4State, ApprovalEffect> toolSucceeded(M4State s) {
            if (s.phase() != WorkflowPhase.Executing) {
                return StepResult.disabled();
            }
            return StepResult.of(
                    new M4State(WorkflowPhase.Completed, s.abortRequested(), ExternalState.Applied),
                    "completed");
        }

        @Invariant("externalConsistency")
        public boolean externalConsistency(M4State s) {
            if (s.phase() == WorkflowPhase.Aborted) {
                return s.externalState() == ExternalState.NotApplied;
            }
            return true;
        }
    }

    // -------------------------------------------------------------------------
    // M5: Remove fair = true from escalationTimerFired / expiryTimerFired
    // -------------------------------------------------------------------------

    @Test
    void mutationM5RemovesTimerFairness() {
        VerificationReport<ApprovalState> report = JavaModelChecker.verify(new M5UnfairTimerSpec());

        assertThat(report.passed()).isFalse();
        assertThat(report.violations())
                .anySatisfy(v -> {
                    assertThat(v.kind()).isEqualTo(Violation.Kind.LIVENESS);
                    assertThat(v.propertyName()).isEqualTo("alwaysTerminates");
                    assertThat(v.prefix()).isNotNull();
                    assertThat(v.cycle()).isNotEmpty();
                });
    }

    @VerifiedWorkflow(name = "M5UnfairTimer")
    static final class M5UnfairTimerSpec {

        @InitialState
        public ApprovalState initialState() {
            return ApprovalState.initial();
        }

        @Action(idempotent = true)
        public StepResult<ApprovalState, ApprovalEffect> humanApprove(
                ApprovalState s, Reviewer reviewer, @Range(min = 1, max = 1) int planVersion) {
            if (!s.phase().isReviewPhase() || !reviewer.isEligible(s.phase()) || planVersion != s.version()) {
                return StepResult.noOp(s, "ignored");
            }
            if (s.approvals().contains(reviewer)) {
                return StepResult.noOp(s, "dup");
            }
            Set<Reviewer> next = new HashSet<>(s.approvals());
            next.add(reviewer);
            if (next.size() >= 2) {
                return StepResult.of(
                        new ApprovalState(
                                WorkflowPhase.Executing,
                                s.version(),
                                Set.copyOf(next),
                                s.abortRequested(),
                                s.externalState(),
                                s.version(),
                                1),
                        new ApprovalEffect.ExecuteTool(s.version(), 1),
                        "quorum");
            }
            return StepResult.of(
                    new ApprovalState(
                            s.phase(),
                            s.version(),
                            Set.copyOf(next),
                            s.abortRequested(),
                            s.externalState(),
                            s.executedVersion(),
                            s.attempts()),
                    "approved");
        }

        // SABOTAGE M5: fair = false on escalationTimerFired allows infinite stall in PendingReview
        @Action(fair = false)
        public StepResult<ApprovalState, ApprovalEffect> escalationTimerFired(ApprovalState s) {
            if (s.phase() != WorkflowPhase.PendingReview) {
                return StepResult.disabled();
            }
            return StepResult.of(
                    new ApprovalState(
                            WorkflowPhase.Escalated,
                            s.version(),
                            s.approvals(),
                            s.abortRequested(),
                            s.externalState(),
                            s.executedVersion(),
                            s.attempts()),
                    "escalated");
        }

        @Action(fair = true)
        public StepResult<ApprovalState, ApprovalEffect> expiryTimerFired(ApprovalState s) {
            if (s.phase() != WorkflowPhase.Escalated) {
                return StepResult.disabled();
            }
            return StepResult.of(
                    new ApprovalState(
                            WorkflowPhase.Expired,
                            s.version(),
                            s.approvals(),
                            s.abortRequested(),
                            s.externalState(),
                            s.executedVersion(),
                            s.attempts()),
                    "expired");
        }

        @Action(fair = true)
        public StepResult<ApprovalState, ApprovalEffect> toolSucceeded(ApprovalState s) {
            if (s.phase() != WorkflowPhase.Executing) {
                return StepResult.disabled();
            }
            return StepResult.of(
                    new ApprovalState(
                            WorkflowPhase.Completed,
                            s.version(),
                            s.approvals(),
                            s.abortRequested(),
                            ExternalState.Applied,
                            s.executedVersion(),
                            s.attempts()),
                    "completed");
        }

        @Absorbing("isTerminal")
        public boolean isTerminal(ApprovalState s) {
            return s.phase().isTerminal();
        }

        @Eventually("alwaysTerminates")
        public boolean alwaysTerminates(ApprovalState s) {
            return s.phase().isTerminal();
        }
    }

    // -------------------------------------------------------------------------
    // M6: Remove fair = true from compensationSucceeded (breaks abortPending ~> abortSettled)
    //     and verify ignoring abortRequested on probeConfirmedApplied also fails
    // -------------------------------------------------------------------------

    @Test
    void mutationM6BreaksAbortLeadsTo() {
        // M6a: compensationSucceeded loses fair = true -> LEADS_TO violation with lasso
        VerificationReport<ApprovalState> reportUnfairComp =
                JavaModelChecker.verify(new M6UnfairCompensationSpec());

        assertThat(reportUnfairComp.passed()).isFalse();
        assertThat(reportUnfairComp.violations())
                .anySatisfy(v -> {
                    assertThat(v.kind()).isEqualTo(Violation.Kind.LEADS_TO);
                    assertThat(v.propertyName()).contains("abortPending ~> abortSettled");
                    assertThat(v.prefix()).isNotNull();
                    assertThat(v.cycle()).isNotEmpty();
                });

        // M6b: probeConfirmedApplied ignores abortRequested -> Completed -> INVARIANT abortRespected + LEADS_TO
        VerificationReport<ApprovalState> reportIgnoredAbort =
                JavaModelChecker.verify(new M6ProbeIgnoresAbortSpec());

        assertThat(reportIgnoredAbort.passed()).isFalse();
        assertThat(reportIgnoredAbort.violations())
                .anySatisfy(v -> {
                    assertThat(v.kind()).isEqualTo(Violation.Kind.INVARIANT);
                    assertThat(v.propertyName()).isEqualTo("abortRespected");
                });
        assertThat(reportIgnoredAbort.violations())
                .anySatisfy(v -> {
                    assertThat(v.kind()).isEqualTo(Violation.Kind.LEADS_TO);
                    assertThat(v.propertyName()).contains("abortPending ~> abortSettled");
                });
    }

    @VerifiedWorkflow(name = "M6UnfairCompensation")
    @LeadsTo(from = "abortPending", to = "abortSettled", description = "abortPending ~> abortSettled")
    static final class M6UnfairCompensationSpec {

        @InitialState
        public ApprovalState initialState() {
            return new ApprovalState(
                    WorkflowPhase.Reconciling, 1, Set.of(Reviewer.ALICE, Reviewer.BOB), true, ExternalState.Applied, 1, 1);
        }

        @Action(idempotent = true)
        public StepResult<ApprovalState, ApprovalEffect> operatorAbort(ApprovalState s) {
            return StepResult.noOp(s, "abort already requested");
        }

        @Action(fair = true)
        public StepResult<ApprovalState, ApprovalEffect> probeConfirmedApplied(ApprovalState s) {
            if (s.phase() != WorkflowPhase.Reconciling) {
                return StepResult.disabled();
            }
            return StepResult.of(
                    new ApprovalState(
                            WorkflowPhase.Compensating,
                            s.version(),
                            s.approvals(),
                            s.abortRequested(),
                            s.externalState(),
                            s.executedVersion(),
                            s.attempts()),
                    new ApprovalEffect.CompensateTool(s.version()),
                    "compensating");
        }

        // SABOTAGE M6a: fair = false on compensationSucceeded allows stalling in Compensating forever
        @Action(fair = false)
        public StepResult<ApprovalState, ApprovalEffect> compensationSucceeded(ApprovalState s) {
            if (s.phase() != WorkflowPhase.Compensating) {
                return StepResult.disabled();
            }
            return StepResult.of(
                    new ApprovalState(
                            WorkflowPhase.RolledBack,
                            s.version(),
                            s.approvals(),
                            s.abortRequested(),
                            ExternalState.RolledBack,
                            s.executedVersion(),
                            s.attempts()),
                    "rolled back");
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

    @VerifiedWorkflow(name = "M6ProbeIgnoresAbort")
    @LeadsTo(from = "abortPending", to = "abortSettled", description = "abortPending ~> abortSettled")
    static final class M6ProbeIgnoresAbortSpec {

        @InitialState
        public ApprovalState initialState() {
            return new ApprovalState(
                    WorkflowPhase.Reconciling, 1, Set.of(Reviewer.ALICE, Reviewer.BOB), true, ExternalState.Applied, 1, 1);
        }

        @Action(fair = true)
        public StepResult<ApprovalState, ApprovalEffect> probeConfirmedApplied(ApprovalState s) {
            if (s.phase() != WorkflowPhase.Reconciling) {
                return StepResult.disabled();
            }
            // SABOTAGE M6b: ignores abortRequested and transitions directly to Completed
            return StepResult.of(
                    new ApprovalState(
                            WorkflowPhase.Completed,
                            s.version(),
                            s.approvals(),
                            s.abortRequested(),
                            s.externalState(),
                            s.executedVersion(),
                            s.attempts()),
                    "completed despite abort");
        }

        @Invariant("abortRespected")
        public boolean abortRespected(ApprovalState s) {
            return !(s.phase() == WorkflowPhase.Completed && s.abortRequested());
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

    // -------------------------------------------------------------------------
    // M7: Inject Instant.now() or mutable field into spec package (ArchUnit kills it)
    // -------------------------------------------------------------------------

    @Test
    void mutationM7InjectsImpureClockAndMutableStateIntoSpecPackage() {
        assertThatThrownBy(() -> PurityRules.assertVerifiedWorkflowPurity(
                        "com.example.verified.purityfixtures.clockleak"))
                .isInstanceOf(AssertionError.class)
                .hasMessageContaining("Instant.now");

        assertThatThrownBy(() -> PurityRules.assertVerifiedWorkflowPurity(
                        "com.example.verified.purityfixtures.mutablestate"))
                .isInstanceOf(AssertionError.class)
                .hasMessageContaining("dirty");
    }
}
