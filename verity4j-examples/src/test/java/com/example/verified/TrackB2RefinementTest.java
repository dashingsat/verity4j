package com.example.verified;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.example.verified.spec.AgentActionSpec;
import com.example.verified.spec.AgentActionSystemSpec;
import com.example.verified.spec.ApprovalEffect;
import com.example.verified.spec.ApprovalState;
import com.example.verified.spec.ExternalState;
import com.example.verified.spec.Reviewer;
import com.example.verified.spec.WorkflowPhase;
import com.example.verified.spec.WorldState;
import com.example.verified.temporal.AgentActionWorkflow;
import com.example.verified.temporal.AgentActionWorkflowImpl;
import com.example.verified.temporal.ApprovalRequest;
import com.example.verified.temporal.SimulatedToolActivitiesImpl;
import com.example.verified.temporal.SimulatedToolActivitiesImpl.FaultMode;
import com.example.verified.temporal.SimulatedToolActivitiesImpl.TargetRecord;
import com.example.verified.temporal.SimulatedToolActivitiesImpl.TargetState;
import com.example.verified.temporal.ToolCallResult;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.tngtech.archunit.core.domain.JavaClass;
import com.tngtech.archunit.core.domain.JavaClasses;
import com.tngtech.archunit.core.importer.ClassFileImporter;
import io.temporal.client.WorkflowClient;
import io.temporal.client.WorkflowOptions;
import io.temporal.client.WorkflowStub;
import io.temporal.testing.TestWorkflowEnvironment;
import io.temporal.worker.Worker;
import io.verity4j.core.annotation.Action;
import io.verity4j.core.annotation.Fairness;
import io.verity4j.core.annotation.InitialState;
import io.verity4j.core.annotation.Invariant;
import io.verity4j.core.annotation.VerifiedWorkflow;
import io.verity4j.core.effect.ObservedStep;
import io.verity4j.core.effect.StepResult;
import io.verity4j.core.engine.ExecutionTrace;
import io.verity4j.core.engine.JavaModelChecker;
import io.verity4j.core.engine.TraceConformanceVerifier;
import io.verity4j.core.engine.TraceStep;
import io.verity4j.core.engine.VerificationOptions;
import io.verity4j.core.engine.VerificationReport;
import io.verity4j.core.engine.Violation;
import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.RecordComponent;
import java.util.Arrays;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;

/**
 * Phase B2 contract, anti-oracle, closed-world refinement, negative mutation,
 * and single-probe Temporal verification tests (REQ-B2-01 through REQ-B2-03).
 */
class TrackB2RefinementTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();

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

    // -------------------------------------------------------------------------
    // 1. Public Reflection Contracts (REQ-B2-01, REQ-B2-02, REQ-B2-03)
    // -------------------------------------------------------------------------

    @Test
    void enforcesReflectionContractsOnApprovalStateWorldStateToolCallResultAndSpecs() throws Exception {
        // ApprovalState: exact 6 components, no ExternalState
        assertThat(ApprovalState.class.isRecord()).isTrue();
        RecordComponent[] approvalComponents = ApprovalState.class.getRecordComponents();
        assertThat(approvalComponents).hasSize(6);
        assertThat(Arrays.stream(approvalComponents).map(RecordComponent::getName).toList())
                .containsExactly(
                        "phase", "version", "approvals", "abortRequested", "executedVersion", "attempts");
        assertThat(Arrays.stream(approvalComponents).map(RecordComponent::getType).toList())
                .containsExactly(
                        WorkflowPhase.class, int.class, Set.class, boolean.class, int.class, int.class)
                .doesNotContain(ExternalState.class);

        // WorldState: exact 3 components + initial() + null guards
        assertThat(WorldState.class.isRecord()).isTrue();
        RecordComponent[] worldComponents = WorldState.class.getRecordComponents();
        assertThat(worldComponents).hasSize(3);
        assertThat(Arrays.stream(worldComponents).map(RecordComponent::getName).toList())
                .containsExactly("workflow", "remoteState", "remoteAppliedVersion");
        assertThat(Arrays.stream(worldComponents).map(RecordComponent::getType).toList())
                .containsExactly(ApprovalState.class, ExternalState.class, int.class);

        WorldState initial = WorldState.initial();
        assertThat(initial.workflow()).isEqualTo(ApprovalState.initial());
        assertThat(initial.remoteState()).isEqualTo(ExternalState.NotApplied);
        assertThat(initial.remoteAppliedVersion()).isZero();

        assertThatThrownBy(() -> new WorldState(null, ExternalState.NotApplied, 0))
                .isInstanceOf(NullPointerException.class);
        assertThatThrownBy(() -> new WorldState(ApprovalState.initial(), null, 0))
                .isInstanceOf(NullPointerException.class);

        // ToolCallResult: no isAppliedOnTargetAuditOnly, no appliedOnTargetAuditOnly field, no 2-arg ctor
        assertThat(Arrays.stream(ToolCallResult.class.getDeclaredMethods()).map(Method::getName).toList())
                .doesNotContain("isAppliedOnTargetAuditOnly");
        assertThat(Arrays.stream(ToolCallResult.class.getDeclaredFields()).map(Field::getName).toList())
                .doesNotContain("appliedOnTargetAuditOnly");
        assertThat(ToolCallResult.class.getDeclaredConstructor(ToolCallResult.Outcome.class)).isNotNull();
        for (Constructor<?> ctor : ToolCallResult.class.getDeclaredConstructors()) {
            assertThat(ctor.getParameterCount())
                    .as("ToolCallResult must not expose a 2-arg audit-hint constructor: %s", ctor)
                    .isLessThanOrEqualTo(1);
        }

        // AgentActionSpec: single toolTimedOut(ApprovalState), no oracle split methods
        Method singleTimeout = AgentActionSpec.class.getDeclaredMethod("toolTimedOut", ApprovalState.class);
        assertThat(singleTimeout).isNotNull();
        List<String> specMethodNames = Arrays.stream(AgentActionSpec.class.getDeclaredMethods())
                .map(Method::getName)
                .toList();
        assertThat(specMethodNames)
                .doesNotContain("toolTimedOutAfterApply")
                .doesNotContain("toolTimedOutBeforeApply");

        // AgentActionSystemSpec: closed-world toolTimedOut(WorldState, boolean)
        Method systemTimeout = AgentActionSystemSpec.class.getDeclaredMethod(
                "toolTimedOut", WorldState.class, boolean.class);
        assertThat(systemTimeout).isNotNull();
    }

    // -------------------------------------------------------------------------
    // 2. ArchUnit Anti-Oracle Bytecode Check on AgentActionWorkflowImpl
    // -------------------------------------------------------------------------

    @Test
    void workflowImplementationHasZeroOracleReferencesInBytecode() {
        JavaClasses temporalClasses = new ClassFileImporter()
                .importPackages("com.example.verified.temporal");
        List<JavaClass> wfImplFamily = temporalClasses.stream()
                .filter(c -> c.getName().equals(AgentActionWorkflowImpl.class.getName())
                        || c.getName().startsWith(AgentActionWorkflowImpl.class.getName() + "$"))
                .toList();
        assertThat(wfImplFamily).isNotEmpty();

        Set<String> forbiddenNames = Set.of(
                "appliedAuditHint",
                "isAppliedOnTargetAuditOnly",
                "toolTimedOutAfterApply",
                "toolTimedOutBeforeApply");

        for (JavaClass cls : wfImplFamily) {
            // No direct type dependency on ExternalState
            assertThat(cls.getDirectDependenciesFromSelf())
                    .as("Class %s must have zero bytecode dependency on ExternalState", cls.getName())
                    .noneMatch(dep -> dep.getTargetClass().isEquivalentTo(ExternalState.class));

            // No method or constructor calls referencing forbidden oracle symbols
            assertThat(cls.getCodeUnitCallsFromSelf())
                    .as("Class %s must have zero calls to forbidden oracle methods", cls.getName())
                    .noneMatch(call -> forbiddenNames.contains(call.getTarget().getName())
                            || call.getTargetOwner().isEquivalentTo(ExternalState.class));

            // No field accesses referencing forbidden oracle fields or ExternalState
            assertThat(cls.getFieldAccessesFromSelf())
                    .as("Class %s must have zero field accesses to forbidden oracle fields or ExternalState",
                            cls.getName())
                    .noneMatch(access -> forbiddenNames.contains(access.getTarget().getName())
                            || access.getTargetOwner().isEquivalentTo(ExternalState.class));
        }
    }

    // -------------------------------------------------------------------------
    // 3. AgentActionSystemSpec Truthfulness Guards & All 11 Closed-World Goals
    // -------------------------------------------------------------------------

    @Test
    void systemSpecEnforcesClosedWorldTruthfulnessGuardsAndAll11Goals() {
        AgentActionSystemSpec sysSpec = new AgentActionSystemSpec();
        WorldState w0 = sysSpec.initialState();
        WorldState wAlice = sysSpec.humanApprove(w0, Reviewer.ALICE, 1).nextState();
        WorldState wExec = sysSpec.humanApprove(wAlice, Reviewer.BOB, 1).nextState();
        assertThat(wExec.workflow().phase()).isEqualTo(WorkflowPhase.Executing);
        assertThat(wExec.workflow().executedVersion()).isZero();
        assertThat(wExec.remoteState()).isEqualTo(ExternalState.NotApplied);
        assertThat(wExec.remoteAppliedVersion()).isZero();

        // Truthfulness guard 1: probeConfirmedApplied disabled when remoteState == NotApplied
        StepResult<WorldState, ApprovalEffect> timeoutNotApplied = sysSpec.toolTimedOut(wExec, false);
        assertThat(timeoutNotApplied.isDisabled()).isFalse();
        assertThat(timeoutNotApplied.effects()).containsExactly(new ApprovalEffect.ProbeToolStatus(1));
        WorldState wRecNotApplied = timeoutNotApplied.nextState();
        assertThat(wRecNotApplied.workflow().phase()).isEqualTo(WorkflowPhase.Reconciling);
        assertThat(wRecNotApplied.workflow().executedVersion()).isZero();
        assertThat(wRecNotApplied.remoteState()).isEqualTo(ExternalState.NotApplied);
        assertThat(wRecNotApplied.remoteAppliedVersion()).isZero();
        assertThat(sysSpec.probeConfirmedApplied(wRecNotApplied).isDisabled()).isTrue();
        assertThat(sysSpec.probeConfirmedNotApplied(wRecNotApplied).isDisabled()).isFalse();

        // Truthfulness guard 2: probeConfirmedNotApplied disabled when remoteState == Applied
        StepResult<WorldState, ApprovalEffect> timeoutApplied = sysSpec.toolTimedOut(wExec, true);
        assertThat(timeoutApplied.isDisabled()).isFalse();
        assertThat(timeoutApplied.effects()).containsExactly(new ApprovalEffect.ProbeToolStatus(1));
        WorldState wRecApplied = timeoutApplied.nextState();
        assertThat(wRecApplied.workflow().phase()).isEqualTo(WorkflowPhase.Reconciling);
        assertThat(wRecApplied.workflow().executedVersion()).isZero();
        assertThat(wRecApplied.remoteState()).isEqualTo(ExternalState.Applied);
        assertThat(wRecApplied.remoteAppliedVersion()).isEqualTo(1);
        assertThat(sysSpec.probeConfirmedNotApplied(wRecApplied).isDisabled()).isTrue();
        assertThat(sysSpec.probeConfirmedApplied(wRecApplied).isDisabled()).isFalse();

        // Truthfulness guard 3: compensationSucceeded disabled whenever remoteState != Applied
        ApprovalState compensatingWorkflow = new ApprovalState(
                WorkflowPhase.Compensating, 1, Set.of(Reviewer.ALICE, Reviewer.BOB), true, 1, 1);
        WorldState compNotApplied = new WorldState(compensatingWorkflow, ExternalState.NotApplied, 0);
        WorldState compAlreadyRolledBack = new WorldState(compensatingWorkflow, ExternalState.RolledBack, 1);
        WorldState compApplied = new WorldState(compensatingWorkflow, ExternalState.Applied, 1);
        assertThat(sysSpec.compensationSucceeded(compNotApplied).isDisabled()).isTrue();
        assertThat(sysSpec.compensationSucceeded(compAlreadyRolledBack).isDisabled()).isTrue();
        StepResult<WorldState, ApprovalEffect> compOk = sysSpec.compensationSucceeded(compApplied);
        assertThat(compOk.isDisabled()).isFalse();
        assertThat(compOk.nextState().workflow().phase()).isEqualTo(WorkflowPhase.RolledBack);
        assertThat(compOk.nextState().remoteState()).isEqualTo(ExternalState.RolledBack);
        assertThat(compOk.nextState().remoteAppliedVersion()).isEqualTo(1);

        // Full model checking of AgentActionSystemSpec: 170 states, 0 dead effects, 11 goals
        VerificationReport<WorldState> report = JavaModelChecker.verify(
                sysSpec, VerificationOptions.defaults().withCheckDeadEffects(true));
        assertThat(report.passed()).as("Violations: %s", report.violations()).isTrue();
        assertThat(report.distinctStates()).isEqualTo(170);
        assertThat(report.deadEffectTypes()).isEmpty();
        assertThat(report.goalTraces()).hasSize(11);
        assertThat(report.goalTraces().keySet()).containsExactlyInAnyOrderElementsOf(EXPECTED_GOALS);

        // Symmetry reduction on AgentActionSystemSpec shrinks strictly below 170
        VerificationReport<WorldState> symReport = JavaModelChecker.verify(
                sysSpec, VerificationOptions.defaults().withSymmetryReduction(true).withCheckDeadEffects(true));
        assertThat(symReport.passed()).isTrue();
        assertThat(symReport.distinctStates()).isGreaterThan(0).isLessThan(170);

        // Explicit verification of abort_during_ambiguous_timeout_rollback goal trace
        ExecutionTrace<WorldState> abortRollback =
                report.goalTraces().get("abort_during_ambiguous_timeout_rollback");
        assertThat(abortRollback).isNotNull();
        assertThat(hasToolTimedOutWithArg(abortRollback, true))
                .as("abort_during_ambiguous_timeout_rollback must include toolTimedOut(true)")
                .isTrue();
        assertThat(abortRollback.hasAction("probeConfirmedApplied")).isTrue();
        assertThat(abortRollback.hasAction("compensationSucceeded")).isTrue();
        assertThat(abortRollback.finalState().workflow().phase()).isEqualTo(WorkflowPhase.RolledBack);
        assertThat(abortRollback.finalState().remoteState()).isEqualTo(ExternalState.RolledBack);

        // Explicit verification of abort_during_unapplied_timeout_no_rollback goal trace
        ExecutionTrace<WorldState> abortNoRollback =
                report.goalTraces().get("abort_during_unapplied_timeout_no_rollback");
        assertThat(abortNoRollback).isNotNull();
        assertThat(hasToolTimedOutWithArg(abortNoRollback, false))
                .as("abort_during_unapplied_timeout_no_rollback must include toolTimedOut(false)")
                .isTrue();
        assertThat(abortNoRollback.hasAction("probeConfirmedNotApplied")).isTrue();
        assertThat(abortNoRollback.hasAction("compensationSucceeded")).isFalse();
        assertThat(abortNoRollback.finalState().workflow().phase()).isEqualTo(WorkflowPhase.Aborted);
        assertThat(abortNoRollback.finalState().remoteState()).isEqualTo(ExternalState.NotApplied);

        // Explicit verification of happy_path & ambiguous timeout goals
        ExecutionTrace<WorldState> happy = report.goalTraces().get("happy_path");
        assertThat(happy.hasAction("toolTimedOut")).isFalse();
        assertThat(happy.finalState().workflow().phase()).isEqualTo(WorkflowPhase.Completed);

        ExecutionTrace<WorldState> retrySuccess = report.goalTraces().get("ambiguous_timeout_retry_success");
        assertThat(hasToolTimedOutWithArg(retrySuccess, false)).isTrue();
        assertThat(retrySuccess.hasAction("probeConfirmedNotApplied")).isTrue();
        assertThat(retrySuccess.finalState().workflow().attempts()).isEqualTo(2);

        ExecutionTrace<WorldState> alreadyApplied = report.goalTraces().get("ambiguous_timeout_already_applied");
        assertThat(hasToolTimedOutWithArg(alreadyApplied, true)).isTrue();
        assertThat(alreadyApplied.hasAction("probeConfirmedApplied")).isTrue();
        assertThat(alreadyApplied.finalState().workflow().attempts()).isEqualTo(1);
    }

    // -------------------------------------------------------------------------
    // 4. Negative Mutation Tests on AgentActionSpec & AgentActionSystemSpec
    // -------------------------------------------------------------------------

    @Test
    void negativeMutationPrematureExecutedVersionInExecutingFailsWorkflowInvariant() {
        VerificationReport<ApprovalState> report =
                JavaModelChecker.verify(new PrematureExecutedVersionSpec());

        assertThat(report.passed())
                .as("Setting executedVersion != 0 while in Executing must fail noExecutionWithoutCurrentQuorum")
                .isFalse();
        assertThat(report.violations())
                .anySatisfy(v -> {
                    assertThat(v.kind()).isEqualTo(Violation.Kind.INVARIANT);
                    assertThat(v.propertyName()).contains("noExecutionWithoutCurrentQuorum");
                    assertThat(v.message()).doesNotContain("threw exception");
                    assertThat(v.prefix()).isNotNull();
                    assertThat(v.prefix().steps()).isNotEmpty();
                    assertThat(v.prefix().hasAction("reachQuorumPrematureExecutedVersion")).isTrue();
                });
    }

    @Test
    void negativeMutationDoubleExecutionAfterTimeoutTrueFailsSystemInvariants() {
        VerificationReport<WorldState> report =
                JavaModelChecker.verify(new DoubleExecutionAfterTimeoutTrueSpec());

        assertThat(report.passed())
                .as("Re-entering Executing after toolTimedOut(true) must fail system invariants")
                .isFalse();
        assertThat(report.violations())
                .anySatisfy(v -> {
                    assertThat(v.kind()).isEqualTo(Violation.Kind.INVARIANT);
                    assertThat(v.propertyName()).contains("noDoubleExecution");
                    assertThat(v.message()).doesNotContain("threw exception");
                    assertThat(v.prefix()).isNotNull();
                    assertThat(v.prefix().hasAction("sabotageBlindRetry")).isTrue();
                });
        assertThat(report.violations())
                .anySatisfy(v -> {
                    assertThat(v.kind()).isEqualTo(Violation.Kind.INVARIANT);
                    assertThat(v.propertyName()).contains("externalConsistencyAndConvergence");
                    assertThat(v.message()).doesNotContain("threw exception");
                    assertThat(v.prefix()).isNotNull();
                    assertThat(v.prefix().hasAction("sabotageBlindRetry")).isTrue();
                });
    }

    @VerifiedWorkflow(name = "PrematureExecutedVersionMutation")
    static final class PrematureExecutedVersionSpec {

        private final AgentActionSpec base = new AgentActionSpec();

        @InitialState
        public ApprovalState initialState() {
            return new ApprovalState(
                    WorkflowPhase.PendingReview, 1, Set.of(Reviewer.ALICE), false, 0, 0);
        }

        // SABOTAGE: prematurely sets executedVersion = s.version() upon entering Executing
        @Action
        public StepResult<ApprovalState, ApprovalEffect> reachQuorumPrematureExecutedVersion(ApprovalState s) {
            if (s.phase() != WorkflowPhase.PendingReview) {
                return StepResult.disabled();
            }
            ApprovalState next = new ApprovalState(
                    WorkflowPhase.Executing,
                    s.version(),
                    Set.of(Reviewer.ALICE, Reviewer.BOB),
                    false,
                    s.version(),
                    1);
            return StepResult.of(next, new ApprovalEffect.ExecuteTool(s.version(), 1), "sabotage");
        }

        @Invariant("noExecutionWithoutCurrentQuorum")
        public boolean noExecutionWithoutCurrentQuorum(ApprovalState s) {
            return base.noExecutionWithoutCurrentQuorum(s);
        }
    }

    @VerifiedWorkflow(name = "DoubleExecutionAfterTimeoutTrueMutation")
    static final class DoubleExecutionAfterTimeoutTrueSpec {

        private final AgentActionSystemSpec base = new AgentActionSystemSpec();

        @InitialState
        public WorldState initialState() {
            return new WorldState(
                    new ApprovalState(
                            WorkflowPhase.Executing,
                            1,
                            Set.of(Reviewer.ALICE, Reviewer.BOB),
                            false,
                            0,
                            1),
                    ExternalState.NotApplied,
                    0);
        }

        @Action(fairness = Fairness.WEAK, fairGroup = "execute")
        public StepResult<WorldState, ApprovalEffect> toolTimedOutTrue(WorldState w) {
            return base.toolTimedOut(w, true);
        }

        // SABOTAGE: blindly retries Executing from Reconciling even though remoteState == Applied
        @Action(fairness = Fairness.WEAK, fairGroup = "reconcile")
        public StepResult<WorldState, ApprovalEffect> sabotageBlindRetry(WorldState w) {
            if (w.workflow().phase() != WorkflowPhase.Reconciling) {
                return StepResult.disabled();
            }
            ApprovalState nextWf = new ApprovalState(
                    WorkflowPhase.Executing,
                    w.workflow().version(),
                    w.workflow().approvals(),
                    w.workflow().abortRequested(),
                    0,
                    2);
            return StepResult.of(
                    new WorldState(nextWf, w.remoteState(), w.remoteAppliedVersion()),
                    new ApprovalEffect.ExecuteTool(w.workflow().version(), 2),
                    "sabotage blind retry after remote apply");
        }

        @Invariant("noDoubleExecution")
        public boolean noDoubleExecution(WorldState w) {
            return base.noDoubleExecution(w);
        }

        @Invariant("externalConsistencyAndConvergence")
        public boolean externalConsistencyAndConvergence(WorldState w) {
            return base.externalConsistencyAndConvergence(w);
        }
    }

    // -------------------------------------------------------------------------
    // 5. Single-Probe Temporal Runtime Checks (REQ-B2-03)
    // -------------------------------------------------------------------------

    @Test
    void temporalWorkflowPerformsStrictlySingleProbePerAmbiguousOutcome() {
        VerificationReport<ApprovalState> workflowReport = JavaModelChecker.verify(new AgentActionSpec());
        assertThat(workflowReport.passed()).isTrue();
        assertThat(workflowReport.distinctStates()).isEqualTo(146);

        // Case 1: TIMEOUT_AFTER_APPLY -> executeCalls == 1, probeCalls == 1, Completed
        {
            String wfId = "b2-single-probe-timeout-after-apply";
            SingleProbeRun run = executeWorkflow(wfId, activities ->
                    activities.configureFaultMode(wfId, FaultMode.TIMEOUT_AFTER_APPLY, 0L));
            assertThat(run.finalState.phase()).isEqualTo(WorkflowPhase.Completed);
            assertThat(run.finalState.executedVersion()).isEqualTo(1);
            assertThat(run.finalState.attempts()).isEqualTo(1);
            assertThat(run.record.getExecuteCallCount()).isEqualTo(1);
            assertThat(run.record.getProbeCallCount()).isEqualTo(1);
            assertThat(run.record.getCompensateCallCount()).isZero();
            assertThat(run.record.getState()).isEqualTo(TargetState.Applied);
            assertConforms(workflowReport, wfId, run.steps);
        }

        // Case 2: TIMEOUT_BEFORE_APPLY_THEN_SUCCEED -> executeCalls == 2, probeCalls == 1, Completed
        {
            String wfId = "b2-single-probe-timeout-before-then-succeed";
            SingleProbeRun run = executeWorkflow(wfId, activities ->
                    activities.configureFaultMode(wfId, FaultMode.TIMEOUT_BEFORE_APPLY_THEN_SUCCEED, 0L));
            assertThat(run.finalState.phase()).isEqualTo(WorkflowPhase.Completed);
            assertThat(run.finalState.executedVersion()).isEqualTo(1);
            assertThat(run.finalState.attempts()).isEqualTo(2);
            assertThat(run.record.getExecuteCallCount()).isEqualTo(2);
            assertThat(run.record.getProbeCallCount()).isEqualTo(1);
            assertThat(run.record.getCompensateCallCount()).isZero();
            assertThat(run.record.getState()).isEqualTo(TargetState.Applied);
            assertConforms(workflowReport, wfId, run.steps);
        }

        // Case 3: configureExecuteThrowsAfterApply(wfId, true) -> executeCalls == 1, probeCalls == 1, Completed
        {
            String wfId = "b2-single-probe-throws-after-apply";
            SingleProbeRun run = executeWorkflow(wfId, activities ->
                    activities.configureExecuteThrowsAfterApply(wfId, true));
            assertThat(run.finalState.phase()).isEqualTo(WorkflowPhase.Completed);
            assertThat(run.finalState.executedVersion()).isEqualTo(1);
            assertThat(run.finalState.attempts()).isEqualTo(1);
            assertThat(run.record.getExecuteCallCount()).isEqualTo(1);
            assertThat(run.record.getProbeCallCount()).isEqualTo(1);
            assertThat(run.record.getCompensateCallCount()).isZero();
            assertThat(run.record.getState()).isEqualTo(TargetState.Applied);
            assertConforms(workflowReport, wfId, run.steps);
        }

        // Case 4: configureExecuteThrowsAfterApply(wfId, false) -> executeCalls == 2, probeCalls == 2, Failed
        {
            String wfId = "b2-single-probe-throws-before-apply";
            SingleProbeRun run = executeWorkflow(wfId, activities ->
                    activities.configureExecuteThrowsAfterApply(wfId, false));
            assertThat(run.finalState.phase()).isEqualTo(WorkflowPhase.Failed);
            assertThat(run.finalState.executedVersion()).isZero();
            assertThat(run.finalState.attempts()).isEqualTo(2);
            assertThat(run.record.getExecuteCallCount()).isEqualTo(2);
            assertThat(run.record.getProbeCallCount()).isEqualTo(2);
            assertThat(run.record.getCompensateCallCount()).isZero();
            assertThat(run.record.getState()).isEqualTo(TargetState.NotApplied);
            assertConforms(workflowReport, wfId, run.steps);
        }
    }

    private record SingleProbeRun(
            ApprovalState finalState,
            TargetRecord record,
            List<ObservedStep<ApprovalState>> steps) {}

    private static SingleProbeRun executeWorkflow(
            String workflowId,
            java.util.function.Consumer<SimulatedToolActivitiesImpl> configurator) {
        String taskQueue = workflowId + "-queue";
        TestWorkflowEnvironment env = TestWorkflowEnvironment.newInstance();
        try {
            SimulatedToolActivitiesImpl activities = new SimulatedToolActivitiesImpl();
            configurator.accept(activities);

            Worker worker = env.newWorker(taskQueue);
            worker.registerWorkflowImplementationTypes(AgentActionWorkflowImpl.class);
            worker.registerActivitiesImplementations(activities);
            env.start();

            AgentActionWorkflow wf = env.getWorkflowClient().newWorkflowStub(
                    AgentActionWorkflow.class,
                    WorkflowOptions.newBuilder()
                            .setTaskQueue(taskQueue)
                            .setWorkflowId(workflowId)
                            .build());

            WorkflowClient.start(
                    wf::run,
                    new ApprovalRequest("PHASE_B2_TEST", "Single-probe check", 60L, 60L, 0L));
            wf.humanApprove(Reviewer.ALICE, 1);
            wf.humanApprove(Reviewer.BOB, 1);

            ApprovalState finalState = WorkflowStub.fromTyped(wf).getResult(ApprovalState.class);
            List<ObservedStep<ApprovalState>> steps = wf.getObservedTrace().stream()
                    .map(t -> t.toObservedStep(MAPPER, ApprovalState.class, ApprovalEffect.class))
                    .toList();
            return new SingleProbeRun(finalState, activities.getTargetRecord(workflowId), steps);
        } finally {
            env.close();
        }
    }

    private static void assertConforms(
            VerificationReport<ApprovalState> report,
            String workflowId,
            List<ObservedStep<ApprovalState>> steps) {
        TraceConformanceVerifier.ConformanceResult result =
                TraceConformanceVerifier.verify(report.graph(), ApprovalState.initial(), steps);
        assertThat(result.valid())
                .as("Trace conformance failed for %s: %s", workflowId, result.message())
                .isTrue();
    }

    private static boolean hasToolTimedOutWithArg(ExecutionTrace<WorldState> trace, boolean appliedOnRemote) {
        for (TraceStep<WorldState> step : trace.steps()) {
            if ("toolTimedOut".equals(step.actionName())
                    && step.args().size() == 1
                    && Boolean.valueOf(appliedOnRemote).equals(step.args().get(0))) {
                return true;
            }
        }
        return false;
    }
}
