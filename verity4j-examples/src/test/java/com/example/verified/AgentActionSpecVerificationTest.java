package com.example.verified;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.example.verified.spec.AgentActionSpec;
import com.example.verified.spec.AgentActionSystemSpec;
import com.example.verified.testspecs.AgentActionSpecBuggy;
import com.example.verified.spec.ApprovalEffect;
import com.example.verified.spec.ApprovalState;
import com.example.verified.spec.ExternalState;
import com.example.verified.spec.Reviewer;
import com.example.verified.spec.WorkflowPhase;
import com.example.verified.spec.WorldState;
import io.verity4j.core.effect.StepResult;
import io.verity4j.core.engine.ExecutionTrace;
import io.verity4j.core.engine.JavaModelChecker;
import io.verity4j.core.engine.TraceStep;
import io.verity4j.core.engine.VerificationReport;
import io.verity4j.core.engine.Violation;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * Exhaustive formal verification and boundary tests for pure {@link AgentActionSpec}
 * (146 states, 0 goals), closed-world {@link AgentActionSystemSpec} (170 states, 11 goals),
 * and {@link AgentActionSpecBuggy} covering REQ-EX-001..007, REQ-B2-01, REQ-B2-02, GATE-04, GATE-05.
 */
class AgentActionSpecVerificationTest {

    private static final List<String> EXPECTED_GOALS = List.of(
            "happy_path",
            "duplicate_approval_idempotent",
            "stale_approval_after_agent_amend",
            "escalation_quorum",
            "escalation_then_expiry",
            "human_rejection",
            "ambiguous_timeout_retry_success",
            "ambiguous_timeout_already_applied",
            "abort_during_ambiguous_timeout_rollback",
            "abort_during_unapplied_timeout_no_rollback",
            "post_terminal_signal_ignored");

    @Test
    void verifiedWorkflowAndSystemSpecsPassExhaustiveVerification() {
        // 1. Pure workflow-observable AgentActionSpec: 146 distinct states, 0 @Goals
        VerificationReport<ApprovalState> workflowReport = JavaModelChecker.verify(new AgentActionSpec());

        assertThatCode(workflowReport::assertPassed).doesNotThrowAnyException();
        assertThat(workflowReport.passed()).isTrue();
        assertThat(workflowReport.violations()).isEmpty();
        assertThat(workflowReport.distinctStates()).isEqualTo(146);
        assertThat(workflowReport.totalTransitions()).isGreaterThan(0);
        assertThat(workflowReport.elapsedMs()).isLessThan(1000L);
        assertThat(workflowReport.graph().toMermaidDiagram()).startsWith("stateDiagram-v2");
        assertThat(workflowReport.goalTraces()).isEmpty();

        // 2. Closed-world AgentActionSystemSpec: 170 distinct states, all 11 @Goals + remote invariants
        VerificationReport<WorldState> systemReport = JavaModelChecker.verify(new AgentActionSystemSpec());

        assertThatCode(systemReport::assertPassed).doesNotThrowAnyException();
        assertThat(systemReport.passed()).isTrue();
        assertThat(systemReport.violations()).isEmpty();
        assertThat(systemReport.distinctStates()).isEqualTo(170);
        assertThat(systemReport.totalTransitions()).isGreaterThan(0);
        assertThat(systemReport.elapsedMs()).isLessThan(1000L);
        assertThat(systemReport.graph().toMermaidDiagram()).startsWith("stateDiagram-v2");

        assertThat(systemReport.goalTraces()).hasSize(11);
        assertThat(systemReport.goalTraces().keySet()).containsExactlyInAnyOrderElementsOf(EXPECTED_GOALS);

        for (String goalName : EXPECTED_GOALS) {
            ExecutionTrace<WorldState> trace = systemReport.goalTraces().get(goalName);
            assertThat(trace).as("trace for goal '%s'", goalName).isNotNull();
            assertThat(trace.initialState()).isEqualTo(WorldState.initial());
            assertThat(trace.steps()).as("steps for goal '%s'", goalName).isNotEmpty();
        }

        // Concrete semantic checks on synthesized closed-world goal traces
        ExecutionTrace<WorldState> happy = systemReport.goalTraces().get("happy_path");
        assertThat(happy.hasAction("toolTimedOut")).isFalse();
        assertThat(happy.finalState().workflow().phase()).isEqualTo(WorkflowPhase.Completed);
        assertThat(happy.finalState().workflow().executedVersion()).isEqualTo(1);
        assertThat(happy.finalState().remoteState()).isEqualTo(ExternalState.Applied);
        assertThat(happy.finalState().remoteAppliedVersion()).isEqualTo(1);

        ExecutionTrace<WorldState> dupApprove = systemReport.goalTraces().get("duplicate_approval_idempotent");
        long approveCount = dupApprove.steps().stream()
                .filter(step -> "humanApprove".equals(step.actionName()))
                .count();
        assertThat(approveCount).isGreaterThanOrEqualTo(2);

        ExecutionTrace<WorldState> staleApprove = systemReport.goalTraces().get("stale_approval_after_agent_amend");
        assertThat(staleApprove.hasAction("agentAmendPlan")).isTrue();
        assertThat(staleApprove.hasAction("humanApprove")).isTrue();
        assertThat(staleApprove.finalState().workflow().version()).isEqualTo(2);

        ExecutionTrace<WorldState> escalationQuorum = systemReport.goalTraces().get("escalation_quorum");
        assertThat(escalationQuorum.hasAction("escalationTimerFired")).isTrue();
        assertThat(escalationQuorum.hasAction("humanApprove")).isTrue();

        ExecutionTrace<WorldState> escalationExpiry = systemReport.goalTraces().get("escalation_then_expiry");
        assertThat(escalationExpiry.hasAction("escalationTimerFired")).isTrue();
        assertThat(escalationExpiry.hasAction("expiryTimerFired")).isTrue();
        assertThat(escalationExpiry.finalState().workflow().phase()).isEqualTo(WorkflowPhase.Expired);
        assertThat(escalationExpiry.finalState().remoteState()).isEqualTo(ExternalState.NotApplied);

        ExecutionTrace<WorldState> rejection = systemReport.goalTraces().get("human_rejection");
        assertThat(rejection.hasAction("humanReject")).isTrue();
        assertThat(rejection.finalState().workflow().phase()).isEqualTo(WorkflowPhase.Rejected);

        ExecutionTrace<WorldState> timeoutRetry = systemReport.goalTraces().get("ambiguous_timeout_retry_success");
        assertThat(timeoutRetry.hasAction("toolTimedOut")).isTrue();
        assertThat(timeoutRetry.hasAction("probeConfirmedNotApplied")).isTrue();
        assertThat(timeoutRetry.finalState().workflow().phase()).isEqualTo(WorkflowPhase.Completed);
        assertThat(timeoutRetry.finalState().workflow().attempts()).isEqualTo(2);
        assertThat(timeoutRetry.finalState().remoteState()).isEqualTo(ExternalState.Applied);

        ExecutionTrace<WorldState> timeoutApplied = systemReport.goalTraces().get("ambiguous_timeout_already_applied");
        assertThat(timeoutApplied.hasAction("toolTimedOut")).isTrue();
        assertThat(timeoutApplied.hasAction("probeConfirmedApplied")).isTrue();
        assertThat(timeoutApplied.finalState().workflow().phase()).isEqualTo(WorkflowPhase.Completed);
        assertThat(timeoutApplied.finalState().workflow().attempts()).isEqualTo(1);
        assertThat(timeoutApplied.finalState().remoteState()).isEqualTo(ExternalState.Applied);

        ExecutionTrace<WorldState> abortRollback =
                systemReport.goalTraces().get("abort_during_ambiguous_timeout_rollback");
        assertThat(abortRollback.hasAction("operatorAbort")).isTrue();
        assertThat(abortRollback.hasAction("toolTimedOut")).isTrue();
        assertThat(abortRollback.hasAction("probeConfirmedApplied")).isTrue();
        assertThat(abortRollback.hasAction("compensationSucceeded")).isTrue();
        assertThat(abortRollback.finalState().workflow().phase()).isEqualTo(WorkflowPhase.RolledBack);
        assertThat(abortRollback.finalState().remoteState()).isEqualTo(ExternalState.RolledBack);

        ExecutionTrace<WorldState> abortNoRollback =
                systemReport.goalTraces().get("abort_during_unapplied_timeout_no_rollback");
        assertThat(abortNoRollback.hasAction("operatorAbort")).isTrue();
        assertThat(abortNoRollback.hasAction("toolTimedOut")).isTrue();
        assertThat(abortNoRollback.hasAction("probeConfirmedNotApplied")).isTrue();
        assertThat(abortNoRollback.hasAction("compensationSucceeded")).isFalse();
        assertThat(abortNoRollback.finalState().workflow().phase()).isEqualTo(WorkflowPhase.Aborted);
        assertThat(abortNoRollback.finalState().remoteState()).isEqualTo(ExternalState.NotApplied);

        ExecutionTrace<WorldState> postTerminal = systemReport.goalTraces().get("post_terminal_signal_ignored");
        assertThat(postTerminal.finalState().workflow().phase().isTerminal()).isTrue();
    }

    @Test
    void verificationIsDeterministicAcrossRuns() {
        // Pure AgentActionSpec determinism (146 states)
        VerificationReport<ApprovalState> wf1 = JavaModelChecker.verify(new AgentActionSpec());
        VerificationReport<ApprovalState> wf2 = JavaModelChecker.verify(new AgentActionSpec());
        VerificationReport<ApprovalState> wf3 = JavaModelChecker.verify(new AgentActionSpec());

        for (VerificationReport<ApprovalState> run : List.of(wf1, wf2, wf3)) {
            assertThat(run.passed()).isTrue();
            assertThat(run.distinctStates()).isEqualTo(146);
            assertThat(run.goalTraces()).isEmpty();
        }
        assertThat(wf2.totalTransitions()).isEqualTo(wf1.totalTransitions());
        assertThat(wf3.totalTransitions()).isEqualTo(wf1.totalTransitions());
        assertThat(wf2.maxDepth()).isEqualTo(wf1.maxDepth());
        assertThat(wf3.maxDepth()).isEqualTo(wf1.maxDepth());
        assertThat(wf2.graph().toMermaidDiagram()).isEqualTo(wf1.graph().toMermaidDiagram());
        assertThat(wf3.graph().toMermaidDiagram()).isEqualTo(wf1.graph().toMermaidDiagram());

        // Closed-world AgentActionSystemSpec determinism (170 states, 11 goals)
        VerificationReport<WorldState> run1 = JavaModelChecker.verify(new AgentActionSystemSpec());
        VerificationReport<WorldState> run2 = JavaModelChecker.verify(new AgentActionSystemSpec());
        VerificationReport<WorldState> run3 = JavaModelChecker.verify(new AgentActionSystemSpec());

        for (VerificationReport<WorldState> run : List.of(run1, run2, run3)) {
            assertThat(run.passed()).isTrue();
            assertThat(run.distinctStates()).isEqualTo(170);
        }

        assertThat(run2.totalTransitions()).isEqualTo(run1.totalTransitions());
        assertThat(run3.totalTransitions()).isEqualTo(run1.totalTransitions());
        assertThat(run2.maxDepth()).isEqualTo(run1.maxDepth());
        assertThat(run3.maxDepth()).isEqualTo(run1.maxDepth());

        assertThat(run2.goalTraces().keySet()).containsExactlyElementsOf(run1.goalTraces().keySet());
        assertThat(run3.goalTraces().keySet()).containsExactlyElementsOf(run1.goalTraces().keySet());

        for (String goalName : run1.goalTraces().keySet()) {
            List<String> seq1 = actionSignatureSequence(run1.goalTraces().get(goalName));
            List<String> seq2 = actionSignatureSequence(run2.goalTraces().get(goalName));
            List<String> seq3 = actionSignatureSequence(run3.goalTraces().get(goalName));
            assertThat(seq2).as("goal '%s' run 2 determinism", goalName).isEqualTo(seq1);
            assertThat(seq3).as("goal '%s' run 3 determinism", goalName).isEqualTo(seq1);
        }

        String mermaid1 = run1.graph().toMermaidDiagram();
        assertThat(run2.graph().toMermaidDiagram()).isEqualTo(mermaid1);
        assertThat(run3.graph().toMermaidDiagram()).isEqualTo(mermaid1);
    }

    @Test
    void buggySpecCaughtByModelChecker() {
        VerificationReport<AgentActionSpecBuggy.BuggyState> report =
                JavaModelChecker.verify(new AgentActionSpecBuggy());

        assertThat(report.passed()).isFalse();

        // Bug 1a: IDEMPOTENCE on humanApprove
        List<Violation> idempotenceViolations = report.violations().stream()
                .filter(v -> v.kind() == Violation.Kind.IDEMPOTENCE && "humanApprove".equals(v.propertyName()))
                .toList();
        assertThat(idempotenceViolations).isNotEmpty();
        assertThat(idempotenceViolations.get(0).prefix()).isNotNull();
        assertThat(idempotenceViolations.get(0).prefix().steps()).isNotEmpty();

        // Bug 1b: INVARIANT noExecutionWithoutDistinctQuorum
        List<Violation> quorumViolations = report.violations().stream()
                .filter(v -> v.kind() == Violation.Kind.INVARIANT && isQuorumInvariantName(v.propertyName()))
                .toList();
        assertThat(quorumViolations)
                .as("Expected Bug 1 invariant violation (noExecutionWithoutDistinctQuorum) in %s", report.violations())
                .isNotEmpty();
        assertThat(quorumViolations.get(0).prefix()).isNotNull();
        assertThat(quorumViolations.get(0).prefix().steps()).isNotEmpty();

        // Bug 2: INVARIANT externalConsistency
        List<Violation> externalViolations = report.violations().stream()
                .filter(v -> v.kind() == Violation.Kind.INVARIANT && isExternalConsistencyName(v.propertyName()))
                .toList();
        assertThat(externalViolations)
                .as("Expected Bug 2 invariant violation (externalConsistency) in %s", report.violations())
                .isNotEmpty();
        assertThat(externalViolations.get(0).prefix()).isNotNull();
        assertThat(externalViolations.get(0).prefix().steps()).isNotEmpty();
    }

    @Test
    void buggySpecAssertPassedThrows() {
        VerificationReport<AgentActionSpecBuggy.BuggyState> report =
                JavaModelChecker.verify(new AgentActionSpecBuggy());

        assertThatThrownBy(report::assertPassed)
                .isInstanceOf(AssertionError.class)
                .satisfies(ex -> {
                    String msg = ex.getMessage();
                    assertThat(msg).contains("humanApprove");
                    assertThat(msg)
                            .as("assertPassed message must name Bug 1 quorum invariant")
                            .satisfiesAnyOf(
                                    m -> assertThat(m).contains("No execution without distinct quorum"),
                                    m -> assertThat(m).contains("noExecutionWithoutDistinctQuorum"));
                    assertThat(msg)
                            .as("assertPassed message must name Bug 2 externalConsistency invariant")
                            .satisfiesAnyOf(
                                    m -> assertThat(m).contains("Aborted state must not leak an applied external side effect"),
                                    m -> assertThat(m).contains("externalConsistency"));
                });
    }

    @Test
    void enforcesApprovalBoundaries() {
        AgentActionSpec spec = new AgentActionSpec();
        ApprovalState s0 = spec.initialState();
        assertThat(s0).isEqualTo(ApprovalState.initial());

        // First primary approval: ALICE on v1 -> stays PendingReview
        StepResult<ApprovalState, ApprovalEffect> rAlice = spec.humanApprove(s0, Reviewer.ALICE, 1);
        assertThat(rAlice.isDisabled()).isFalse();
        assertThat(rAlice.effects()).isEmpty();
        ApprovalState afterAlice = rAlice.nextState();
        assertThat(afterAlice.phase()).isEqualTo(WorkflowPhase.PendingReview);
        assertThat(afterAlice.approvals()).containsExactly(Reviewer.ALICE);

        // Duplicate ALICE approval -> stuttering noOp
        StepResult<ApprovalState, ApprovalEffect> rDupAlice = spec.humanApprove(afterAlice, Reviewer.ALICE, 1);
        assertThat(rDupAlice.isDisabled()).isFalse();
        assertThat(rDupAlice.nextState()).isEqualTo(afterAlice);
        assertThat(rDupAlice.effects()).isEmpty();

        // Ineligible SEC_ONCALL in PendingReview -> noOp
        StepResult<ApprovalState, ApprovalEffect> rSecPending =
                spec.humanApprove(afterAlice, Reviewer.SEC_ONCALL, 1);
        assertThat(rSecPending.isDisabled()).isFalse();
        assertThat(rSecPending.nextState()).isEqualTo(afterAlice);
        assertThat(rSecPending.effects()).isEmpty();

        // Stale / mismatched planVersion (2 while state is 1) -> noOp
        StepResult<ApprovalState, ApprovalEffect> rWrongVersion = spec.humanApprove(afterAlice, Reviewer.BOB, 2);
        assertThat(rWrongVersion.isDisabled()).isFalse();
        assertThat(rWrongVersion.nextState()).isEqualTo(afterAlice);
        assertThat(rWrongVersion.effects()).isEmpty();

        // Second distinct primary approval: BOB on v1 -> quorum reached -> Executing (executedVersion == 0) + ExecuteTool(1, 1)
        StepResult<ApprovalState, ApprovalEffect> rQuorum = spec.humanApprove(afterAlice, Reviewer.BOB, 1);
        assertThat(rQuorum.isDisabled()).isFalse();
        ApprovalState executing = rQuorum.nextState();
        assertThat(executing.phase()).isEqualTo(WorkflowPhase.Executing);
        assertThat(executing.approvals()).containsExactlyInAnyOrder(Reviewer.ALICE, Reviewer.BOB);
        assertThat(executing.attempts()).isEqualTo(1);
        assertThat(executing.executedVersion()).isEqualTo(0);
        assertThat(rQuorum.effects()).containsExactly(new ApprovalEffect.ExecuteTool(1, 1));

        // SEC_ONCALL in Escalated counts toward quorum
        ApprovalState escalated = spec.escalationTimerFired(afterAlice).nextState();
        assertThat(escalated.phase()).isEqualTo(WorkflowPhase.Escalated);
        StepResult<ApprovalState, ApprovalEffect> rSecEscalated =
                spec.humanApprove(escalated, Reviewer.SEC_ONCALL, 1);
        assertThat(rSecEscalated.isDisabled()).isFalse();
        assertThat(rSecEscalated.nextState().phase()).isEqualTo(WorkflowPhase.Executing);
        assertThat(rSecEscalated.nextState().approvals())
                .containsExactlyInAnyOrder(Reviewer.ALICE, Reviewer.SEC_ONCALL);
        assertThat(rSecEscalated.nextState().attempts()).isEqualTo(1);
        assertThat(rSecEscalated.effects()).containsExactly(new ApprovalEffect.ExecuteTool(1, 1));

        // Approve in Executing, Completed, and Aborted -> noOp
        StepResult<ApprovalState, ApprovalEffect> rInExecuting = spec.humanApprove(executing, Reviewer.ALICE, 1);
        assertThat(rInExecuting.isDisabled()).isFalse();
        assertThat(rInExecuting.nextState()).isEqualTo(executing);
        assertThat(rInExecuting.effects()).isEmpty();

        ApprovalState completed = spec.toolSucceeded(executing).nextState();
        assertThat(completed.phase()).isEqualTo(WorkflowPhase.Completed);
        assertThat(completed.executedVersion()).isEqualTo(1);
        StepResult<ApprovalState, ApprovalEffect> rInCompleted = spec.humanApprove(completed, Reviewer.ALICE, 1);
        assertThat(rInCompleted.isDisabled()).isFalse();
        assertThat(rInCompleted.nextState()).isEqualTo(completed);
        assertThat(rInCompleted.effects()).isEmpty();

        ApprovalState aborted = spec.operatorAbort(s0).nextState();
        assertThat(aborted.phase()).isEqualTo(WorkflowPhase.Aborted);
        StepResult<ApprovalState, ApprovalEffect> rInAborted = spec.humanApprove(aborted, Reviewer.ALICE, 1);
        assertThat(rInAborted.isDisabled()).isFalse();
        assertThat(rInAborted.nextState()).isEqualTo(aborted);
        assertThat(rInAborted.effects()).isEmpty();

        // humanReject positive & negative boundaries
        StepResult<ApprovalState, ApprovalEffect> rRejectIneligible =
                spec.humanReject(s0, Reviewer.SEC_ONCALL, 1);
        assertThat(rRejectIneligible.isDisabled()).isFalse();
        assertThat(rRejectIneligible.nextState()).isEqualTo(s0);

        StepResult<ApprovalState, ApprovalEffect> rRejectWrongVer = spec.humanReject(s0, Reviewer.ALICE, 2);
        assertThat(rRejectWrongVer.isDisabled()).isFalse();
        assertThat(rRejectWrongVer.nextState()).isEqualTo(s0);

        StepResult<ApprovalState, ApprovalEffect> rRejected = spec.humanReject(s0, Reviewer.ALICE, 1);
        assertThat(rRejected.isDisabled()).isFalse();
        assertThat(rRejected.nextState().phase()).isEqualTo(WorkflowPhase.Rejected);

        StepResult<ApprovalState, ApprovalEffect> rRejectIdempotent =
                spec.humanReject(rRejected.nextState(), Reviewer.ALICE, 1);
        assertThat(rRejectIdempotent.isDisabled()).isFalse();
        assertThat(rRejectIdempotent.nextState()).isEqualTo(rRejected.nextState());
    }

    @Test
    void enforcesAmendBoundaries() {
        AgentActionSpec spec = new AgentActionSpec();
        ApprovalState afterAlice = spec.humanApprove(spec.initialState(), Reviewer.ALICE, 1).nextState();

        // Amend in PendingReview (v1 -> v2, clears approvals, stays PendingReview)
        StepResult<ApprovalState, ApprovalEffect> rAmendPending = spec.agentAmendPlan(afterAlice);
        assertThat(rAmendPending.isDisabled()).isFalse();
        assertThat(rAmendPending.effects()).isEmpty();
        ApprovalState v2FromPending = rAmendPending.nextState();
        assertThat(v2FromPending.version()).isEqualTo(2);
        assertThat(v2FromPending.approvals()).isEmpty();
        assertThat(v2FromPending.phase()).isEqualTo(WorkflowPhase.PendingReview);

        // Stale v1 approval after amend -> noOp
        StepResult<ApprovalState, ApprovalEffect> rStale = spec.humanApprove(v2FromPending, Reviewer.BOB, 1);
        assertThat(rStale.isDisabled()).isFalse();
        assertThat(rStale.nextState()).isEqualTo(v2FromPending);
        assertThat(rStale.effects()).isEmpty();

        // Amend in Escalated (v1 -> v2, clears approvals, resets phase to PendingReview)
        ApprovalState escalated = spec.escalationTimerFired(afterAlice).nextState();
        StepResult<ApprovalState, ApprovalEffect> rAmendEscalated = spec.agentAmendPlan(escalated);
        assertThat(rAmendEscalated.isDisabled()).isFalse();
        assertThat(rAmendEscalated.effects()).isEmpty();
        ApprovalState v2FromEscalated = rAmendEscalated.nextState();
        assertThat(v2FromEscalated.version()).isEqualTo(2);
        assertThat(v2FromEscalated.approvals()).isEmpty();
        assertThat(v2FromEscalated.phase()).isEqualTo(WorkflowPhase.PendingReview);

        // Amend disabled when version == 2 (in both PendingReview and Escalated)
        assertThat(spec.agentAmendPlan(v2FromPending).isDisabled()).isTrue();
        ApprovalState v2Escalated = spec.escalationTimerFired(v2FromPending).nextState();
        assertThat(spec.agentAmendPlan(v2Escalated).isDisabled()).isTrue();

        // Amend disabled in Executing and terminal phases
        ApprovalState executing = spec.humanApprove(afterAlice, Reviewer.BOB, 1).nextState();
        assertThat(spec.agentAmendPlan(executing).isDisabled()).isTrue();

        ApprovalState completed = spec.toolSucceeded(executing).nextState();
        assertThat(spec.agentAmendPlan(completed).isDisabled()).isTrue();

        ApprovalState aborted = spec.operatorAbort(afterAlice).nextState();
        assertThat(spec.agentAmendPlan(aborted).isDisabled()).isTrue();

        ApprovalState rejected = spec.humanReject(afterAlice, Reviewer.BOB, 1).nextState();
        assertThat(spec.agentAmendPlan(rejected).isDisabled()).isTrue();

        ApprovalState expired = spec.expiryTimerFired(escalated).nextState();
        assertThat(spec.agentAmendPlan(expired).isDisabled()).isTrue();
    }

    @Test
    void enforcesTimerBoundaries() {
        AgentActionSpec spec = new AgentActionSpec();
        ApprovalState s0 = spec.initialState();

        // escalationTimerFired: PendingReview -> Escalated
        StepResult<ApprovalState, ApprovalEffect> rEsc = spec.escalationTimerFired(s0);
        assertThat(rEsc.isDisabled()).isFalse();
        assertThat(rEsc.effects()).isEmpty();
        ApprovalState escalated = rEsc.nextState();
        assertThat(escalated.phase()).isEqualTo(WorkflowPhase.Escalated);

        // escalationTimerFired disabled in Escalated, Executing, and terminal
        assertThat(spec.escalationTimerFired(escalated).isDisabled()).isTrue();
        ApprovalState executing =
                spec.humanApprove(spec.humanApprove(s0, Reviewer.ALICE, 1).nextState(), Reviewer.BOB, 1)
                        .nextState();
        assertThat(spec.escalationTimerFired(executing).isDisabled()).isTrue();
        ApprovalState completed = spec.toolSucceeded(executing).nextState();
        assertThat(spec.escalationTimerFired(completed).isDisabled()).isTrue();

        // expiryTimerFired: Escalated -> Expired
        StepResult<ApprovalState, ApprovalEffect> rExp = spec.expiryTimerFired(escalated);
        assertThat(rExp.isDisabled()).isFalse();
        assertThat(rExp.effects()).isEmpty();
        assertThat(rExp.nextState().phase()).isEqualTo(WorkflowPhase.Expired);

        // expiryTimerFired disabled in PendingReview, Executing, and terminal
        assertThat(spec.expiryTimerFired(s0).isDisabled()).isTrue();
        assertThat(spec.expiryTimerFired(executing).isDisabled()).isTrue();
        assertThat(spec.expiryTimerFired(completed).isDisabled()).isTrue();
    }

    @Test
    void enforcesAbortReconciliationAndAttemptCap() {
        AgentActionSpec spec = new AgentActionSpec();
        ApprovalState s0 = spec.initialState();

        // operatorAbort immediate in PendingReview & Escalated
        StepResult<ApprovalState, ApprovalEffect> abortPending = spec.operatorAbort(s0);
        assertThat(abortPending.isDisabled()).isFalse();
        assertThat(abortPending.effects()).isEmpty();
        assertThat(abortPending.nextState().phase()).isEqualTo(WorkflowPhase.Aborted);
        assertThat(abortPending.nextState().abortRequested()).isTrue();

        ApprovalState escalated = spec.escalationTimerFired(s0).nextState();
        StepResult<ApprovalState, ApprovalEffect> abortEscalated = spec.operatorAbort(escalated);
        assertThat(abortEscalated.isDisabled()).isFalse();
        assertThat(abortEscalated.nextState().phase()).isEqualTo(WorkflowPhase.Aborted);
        assertThat(abortEscalated.nextState().abortRequested()).isTrue();

        // Reach Executing (version=1, attempts=1)
        ApprovalState executing1 =
                spec.humanApprove(spec.humanApprove(s0, Reviewer.ALICE, 1).nextState(), Reviewer.BOB, 1)
                        .nextState();
        assertThat(executing1.phase()).isEqualTo(WorkflowPhase.Executing);
        assertThat(executing1.attempts()).isEqualTo(1);

        // Deferred operatorAbort in Executing keeps phase Executing and sets abortRequested=true
        StepResult<ApprovalState, ApprovalEffect> abortInExec = spec.operatorAbort(executing1);
        assertThat(abortInExec.isDisabled()).isFalse();
        assertThat(abortInExec.effects()).isEmpty();
        ApprovalState executingAborted = abortInExec.nextState();
        assertThat(executingAborted.phase()).isEqualTo(WorkflowPhase.Executing);
        assertThat(executingAborted.abortRequested()).isTrue();

        // Single oracle-free toolTimedOut -> Reconciling (executedVersion == 0) + ProbeToolStatus
        StepResult<ApprovalState, ApprovalEffect> timeoutRes = spec.toolTimedOut(executing1);
        assertThat(timeoutRes.isDisabled()).isFalse();
        assertThat(timeoutRes.effects()).containsExactly(new ApprovalEffect.ProbeToolStatus(1));
        ApprovalState reconciling = timeoutRes.nextState();
        assertThat(reconciling.phase()).isEqualTo(WorkflowPhase.Reconciling);
        assertThat(reconciling.executedVersion()).isEqualTo(0);

        // probeConfirmedApplied without abort -> Completed (sets executedVersion = version)
        StepResult<ApprovalState, ApprovalEffect> probeAppliedComplete =
                spec.probeConfirmedApplied(reconciling);
        assertThat(probeAppliedComplete.isDisabled()).isFalse();
        assertThat(probeAppliedComplete.effects()).isEmpty();
        ApprovalState completed = probeAppliedComplete.nextState();
        assertThat(completed.phase()).isEqualTo(WorkflowPhase.Completed);
        assertThat(completed.executedVersion()).isEqualTo(1);

        // Deferred operatorAbort in Reconciling keeps phase Reconciling and sets abortRequested=true
        StepResult<ApprovalState, ApprovalEffect> abortInRec = spec.operatorAbort(reconciling);
        assertThat(abortInRec.isDisabled()).isFalse();
        assertThat(abortInRec.effects()).isEmpty();
        ApprovalState reconcilingAborted = abortInRec.nextState();
        assertThat(reconcilingAborted.phase()).isEqualTo(WorkflowPhase.Reconciling);
        assertThat(reconcilingAborted.abortRequested()).isTrue();

        // probeConfirmedApplied WITH abort -> Compensating (executedVersion == 1) + CompensateTool
        StepResult<ApprovalState, ApprovalEffect> probeAppliedCompensate =
                spec.probeConfirmedApplied(reconcilingAborted);
        assertThat(probeAppliedCompensate.isDisabled()).isFalse();
        assertThat(probeAppliedCompensate.effects()).containsExactly(new ApprovalEffect.CompensateTool(1));
        ApprovalState compensating = probeAppliedCompensate.nextState();
        assertThat(compensating.phase()).isEqualTo(WorkflowPhase.Compensating);
        assertThat(compensating.executedVersion()).isEqualTo(1);

        // Deferred operatorAbort in Compensating keeps phase Compensating (noOp since already abortRequested)
        StepResult<ApprovalState, ApprovalEffect> abortInComp = spec.operatorAbort(compensating);
        assertThat(abortInComp.isDisabled()).isFalse();
        assertThat(abortInComp.nextState().phase()).isEqualTo(WorkflowPhase.Compensating);
        assertThat(abortInComp.nextState().abortRequested()).isTrue();

        // compensationSucceeded -> RolledBack (preserves executedVersion == 1)
        StepResult<ApprovalState, ApprovalEffect> rolledBackRes = spec.compensationSucceeded(compensating);
        assertThat(rolledBackRes.isDisabled()).isFalse();
        assertThat(rolledBackRes.effects()).isEmpty();
        ApprovalState rolledBack = rolledBackRes.nextState();
        assertThat(rolledBack.phase()).isEqualTo(WorkflowPhase.RolledBack);
        assertThat(rolledBack.executedVersion()).isEqualTo(1);

        // probeConfirmedNotApplied WITH abort -> Aborted (no CompensateTool, executedVersion == 0)
        StepResult<ApprovalState, ApprovalEffect> probeNotAppliedAbort =
                spec.probeConfirmedNotApplied(reconcilingAborted);
        assertThat(probeNotAppliedAbort.isDisabled()).isFalse();
        assertThat(probeNotAppliedAbort.effects()).isEmpty();
        assertThat(probeNotAppliedAbort.nextState().phase()).isEqualTo(WorkflowPhase.Aborted);
        assertThat(probeNotAppliedAbort.nextState().executedVersion()).isEqualTo(0);

        // probeConfirmedNotApplied WITHOUT abort at attempts == 1 -> retry Executing(attempts=2, executedVersion=0) + ExecuteTool(1, 2)
        StepResult<ApprovalState, ApprovalEffect> retryRes = spec.probeConfirmedNotApplied(reconciling);
        assertThat(retryRes.isDisabled()).isFalse();
        assertThat(retryRes.effects()).containsExactly(new ApprovalEffect.ExecuteTool(1, 2));
        ApprovalState executing2 = retryRes.nextState();
        assertThat(executing2.phase()).isEqualTo(WorkflowPhase.Executing);
        assertThat(executing2.attempts()).isEqualTo(2);
        assertThat(executing2.executedVersion()).isEqualTo(0);

        // Second ambiguous timeout -> probeConfirmedNotApplied at attempts == 2 -> Failed (never attempts == 3)
        ApprovalState reconciling2 = spec.toolTimedOut(executing2).nextState();
        StepResult<ApprovalState, ApprovalEffect> cappedRes = spec.probeConfirmedNotApplied(reconciling2);
        assertThat(cappedRes.isDisabled()).isFalse();
        assertThat(cappedRes.effects()).isEmpty();
        ApprovalState failed = cappedRes.nextState();
        assertThat(failed.phase()).isEqualTo(WorkflowPhase.Failed);
        assertThat(failed.attempts()).isEqualTo(2);
        assertThat(failed.executedVersion()).isEqualTo(0);

        // Closed-world truthfulness guards on AgentActionSystemSpec
        AgentActionSystemSpec sysSpec = new AgentActionSystemSpec();
        WorldState w0 = sysSpec.initialState();
        WorldState wExec = sysSpec.humanApprove(
                sysSpec.humanApprove(w0, Reviewer.ALICE, 1).nextState(), Reviewer.BOB, 1).nextState();

        WorldState wRecApplied = sysSpec.toolTimedOut(wExec, true).nextState();
        assertThat(wRecApplied.remoteState()).isEqualTo(ExternalState.Applied);
        assertThat(wRecApplied.remoteAppliedVersion()).isEqualTo(1);
        assertThat(sysSpec.probeConfirmedNotApplied(wRecApplied).isDisabled()).isTrue();
        assertThat(sysSpec.probeConfirmedApplied(wRecApplied).isDisabled()).isFalse();

        WorldState wRecNotApplied = sysSpec.toolTimedOut(wExec, false).nextState();
        assertThat(wRecNotApplied.remoteState()).isEqualTo(ExternalState.NotApplied);
        assertThat(wRecNotApplied.remoteAppliedVersion()).isEqualTo(0);
        assertThat(sysSpec.probeConfirmedApplied(wRecNotApplied).isDisabled()).isTrue();
        assertThat(sysSpec.probeConfirmedNotApplied(wRecNotApplied).isDisabled()).isFalse();

        WorldState wComp = sysSpec.probeConfirmedApplied(
                sysSpec.operatorAbort(wRecApplied).nextState()).nextState();
        WorldState wRolledBack = sysSpec.compensationSucceeded(wComp).nextState();
        assertThat(wRolledBack.workflow().phase()).isEqualTo(WorkflowPhase.RolledBack);
        assertThat(wRolledBack.remoteState()).isEqualTo(ExternalState.RolledBack);
        assertThat(wRolledBack.remoteAppliedVersion()).isEqualTo(1);

        // operatorAbort in all terminal phases -> stuttering noOp
        for (ApprovalState terminal : List.of(
                completed,
                rolledBack,
                abortPending.nextState(),
                failed,
                spec.expiryTimerFired(escalated).nextState(),
                spec.humanReject(s0, Reviewer.ALICE, 1).nextState())) {
            assertThat(terminal.phase().isTerminal()).isTrue();
            StepResult<ApprovalState, ApprovalEffect> rTermAbort = spec.operatorAbort(terminal);
            assertThat(rTermAbort.isDisabled()).isFalse();
            assertThat(rTermAbort.nextState()).isEqualTo(terminal);
            assertThat(rTermAbort.effects()).isEmpty();
        }
    }

    private static List<String> actionSignatureSequence(ExecutionTrace<WorldState> trace) {
        return trace.steps().stream()
                .map(AgentActionSpecVerificationTest::formatStep)
                .toList();
    }

    private static String formatStep(TraceStep<WorldState> step) {
        return step.actionName() + step.args() + "->" + step.resultingState();
    }

    private static boolean isQuorumInvariantName(String propertyName) {
        return "No execution without distinct quorum".equals(propertyName)
                || "noExecutionWithoutDistinctQuorum".equals(propertyName);
    }

    private static boolean isExternalConsistencyName(String propertyName) {
        return "Aborted state must not leak an applied external side effect".equals(propertyName)
                || "externalConsistency".equals(propertyName);
    }
}
