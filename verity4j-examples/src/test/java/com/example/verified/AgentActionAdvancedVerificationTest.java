package com.example.verified;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;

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
import com.fasterxml.jackson.databind.ObjectMapper;
import com.tngtech.archunit.core.domain.JavaClass;
import com.tngtech.archunit.core.domain.JavaClasses;
import com.tngtech.archunit.core.importer.ClassFileImporter;
import io.temporal.client.WorkflowClient;
import io.temporal.client.WorkflowOptions;
import io.temporal.client.WorkflowStub;
import io.temporal.common.WorkflowExecutionHistory;
import io.temporal.testing.TestWorkflowEnvironment;
import io.temporal.testing.WorkflowReplayer;
import io.temporal.worker.Worker;
import io.verity4j.core.annotation.Action;
import io.verity4j.core.annotation.EventuallyAlways;
import io.verity4j.core.annotation.InitialState;
import io.verity4j.core.annotation.StepInvariant;
import io.verity4j.core.annotation.Symmetric;
import io.verity4j.core.annotation.VerifiedWorkflow;
import io.verity4j.core.effect.Effect;
import io.verity4j.core.effect.EffectDispatcher;
import io.verity4j.core.effect.ObservedStep;
import io.verity4j.core.effect.Outcome;
import io.verity4j.core.effect.StepResult;
import io.verity4j.core.engine.JavaModelChecker;
import io.verity4j.core.engine.TraceConformanceVerifier;
import io.verity4j.core.engine.VerificationOptions;
import io.verity4j.core.engine.VerificationReport;
import io.verity4j.core.engine.Violation;
import io.verity4j.temporal.ObservedTransition;
import io.verity4j.temporal.TemporalEffectRunner;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.Arrays;
import java.util.List;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;

/**
 * Phase 10 v2 verification suite for upgraded {@link AgentActionSpec} and
 * {@link AgentActionWorkflowImpl} covering REQ-V2-EX-001, REQ-V2-BLD-005,
 * REQ-V2-BLD-006, ADV-V2-BLD-05 Part B, GATE-V2-04, GATE-V2-05, and GATE-V2-09.
 */
class AgentActionAdvancedVerificationTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final Pattern SHA256_HEX = Pattern.compile("^[0-9a-f]{64}$");

    @Test
    void agentActionSpecPassesSymmetryParallelAndDeadEffectModes() {
        AgentActionSpec spec = new AgentActionSpec();

        // 1. Default verification + checkDeadEffects = true
        VerificationOptions defaultDeadCheck = VerificationOptions.defaults()
                .withCheckDeadEffects(true);
        VerificationReport<ApprovalState> report = JavaModelChecker.verify(spec, defaultDeadCheck);

        assertThat(report.passed())
                .as("Upgraded AgentActionSpec must pass default verification + dead-effect check: %s",
                        report.violations())
                .isTrue();
        assertThat(report.violations()).isEmpty();
        assertThat(report.distinctStates()).isEqualTo(146);
        assertThat(report.goalTraces()).isEmpty();
        assertThat(report.deadEffectTypes()).isEmpty();
        assertThat(report.emittedEffectTypes())
                .containsExactlyInAnyOrder(
                        ApprovalEffect.ExecuteTool.class,
                        ApprovalEffect.ProbeToolStatus.class,
                        ApprovalEffect.CompensateTool.class);
        assertThat(report.graphFingerprint()).matches(SHA256_HEX);
        assertThat(report.graphFingerprint()).isEqualTo(report.graph().fingerprint());

        // 2. Parallel BFS (workers = 4) matches serial BFS (workers = 1) identically (GATE-V2-04)
        VerificationReport<ApprovalState> parallelReport =
                JavaModelChecker.verify(spec, defaultDeadCheck.withWorkers(4));

        assertThat(parallelReport.passed()).isTrue();
        assertThat(parallelReport.distinctStates()).isEqualTo(report.distinctStates());
        assertThat(parallelReport.totalTransitions()).isEqualTo(report.totalTransitions());
        assertThat(parallelReport.violations()).isEqualTo(report.violations());
        assertThat(parallelReport.goalTraces()).isEqualTo(report.goalTraces());
        assertThat(parallelReport.graph().toMermaidDiagram())
                .isEqualTo(report.graph().toMermaidDiagram());
        assertThat(parallelReport.graphFingerprint())
                .matches(SHA256_HEX)
                .isEqualTo(report.graphFingerprint());

        // 3. Partitioned symmetry reduction (GATE-V2-05)
        VerificationReport<ApprovalState> symReport = JavaModelChecker.verify(
                spec,
                VerificationOptions.defaults()
                        .withSymmetryReduction(true)
                        .withCheckDeadEffects(true));

        assertThat(symReport.passed())
                .as("Symmetry-reduced AgentActionSpec must pass with 0 violations: %s",
                        symReport.violations())
                .isTrue();
        assertThat(symReport.violations()).isEmpty();
        assertThat(symReport.distinctStates())
                .as("Symmetry reduction over {ALICE, BOB} must shrink state space strictly below 146")
                .isGreaterThan(0)
                .isLessThan(146);
        assertThat(symReport.graph().canonicalizer()).isNotNull();
        assertThat(symReport.graph().canonicalizer().hasSymmetry()).isTrue();
        assertThat(symReport.deadEffectTypes()).isEmpty();

        // Concrete Temporal trace with BOB approving FIRST must conform to symmetry-reduced graph
        List<ObservedStep<ApprovalState>> bobFirstSteps = runConcreteBobFirstTrace();
        assertThat(bobFirstSteps).hasSizeGreaterThanOrEqualTo(3);
        assertThat(bobFirstSteps.get(0).actionName()).isEqualTo("humanApprove");
        assertThat(bobFirstSteps.get(0).resultingState().approvals()).containsExactly(Reviewer.BOB);

        TraceConformanceVerifier.ConformanceResult symConformance =
                TraceConformanceVerifier.verify(symReport.graph(), ApprovalState.initial(), bobFirstSteps);
        assertThat(symConformance.valid())
                .as("Concrete BOB-first Temporal trace must pass symmetry-reduced StateGraph conformance: %s",
                        symConformance.message())
                .isTrue();
        assertThat(symConformance.validatedSteps()).isEqualTo(bobFirstSteps.size());

        // Negative control: tampered trace still rejected by symmetry-reduced StateGraph
        ObservedStep<ApprovalState> tamperedFirst = ObservedStep.of(
                "operatorAbort",
                bobFirstSteps.get(0).args(),
                bobFirstSteps.get(0).resultingState(),
                "tampered");
        List<ObservedStep<ApprovalState>> tampered = List.of(tamperedFirst);
        TraceConformanceVerifier.ConformanceResult tamperedResult =
                TraceConformanceVerifier.verify(symReport.graph(), ApprovalState.initial(), tampered);
        assertThat(tamperedResult.valid()).isFalse();
    }

    @Test
    void agentActionSpecPreservesSecOncallNonSymmetryAndStepInvariants() throws Exception {
        // 1. Reflection check: ALICE & BOB have @Symmetric(group = "primary"); SEC_ONCALL has NONE
        Field aliceField = Reviewer.class.getField("ALICE");
        Field bobField = Reviewer.class.getField("BOB");
        Field secOncallField = Reviewer.class.getField("SEC_ONCALL");

        Symmetric aliceSym = aliceField.getAnnotation(Symmetric.class);
        Symmetric bobSym = bobField.getAnnotation(Symmetric.class);
        Symmetric secSym = secOncallField.getAnnotation(Symmetric.class);

        assertThat(aliceSym)
                .as("Reviewer.ALICE must declare @Symmetric(group = \"primary\")")
                .isNotNull();
        assertThat(aliceSym.group()).isEqualTo("primary");

        assertThat(bobSym)
                .as("Reviewer.BOB must declare @Symmetric(group = \"primary\")")
                .isNotNull();
        assertThat(bobSym.group()).isEqualTo("primary");

        assertThat(secSym)
                .as("Reviewer.SEC_ONCALL must NOT carry @Symmetric (escalation-only reviewer)")
                .isNull();

        // 2. Reflection check: AgentActionSpec & AgentActionSystemSpec declare @StepInvariant and @EventuallyAlways
        List<Method> stepInvariantMethods = Arrays.stream(AgentActionSpec.class.getDeclaredMethods())
                .filter(m -> m.isAnnotationPresent(StepInvariant.class))
                .toList();
        List<Method> systemStepInvariantMethods = Arrays.stream(AgentActionSystemSpec.class.getDeclaredMethods())
                .filter(m -> m.isAnnotationPresent(StepInvariant.class))
                .toList();
        List<Method> eventuallyAlwaysMethods = Arrays.stream(AgentActionSpec.class.getDeclaredMethods())
                .filter(m -> m.isAnnotationPresent(EventuallyAlways.class))
                .toList();

        assertThat(stepInvariantMethods)
                .as("AgentActionSpec must declare @StepInvariant methods")
                .isNotEmpty();
        assertThat(systemStepInvariantMethods)
                .as("AgentActionSystemSpec must declare @StepInvariant methods")
                .isNotEmpty();
        assertThat(eventuallyAlwaysMethods)
                .as("AgentActionSpec must declare an @EventuallyAlways stability predicate")
                .isNotEmpty();

        // 3. Negative tests: mutated specs regressing version (ApprovalState) or RolledBack remoteState (WorldState) fail STEP_INVARIANT
        VerificationReport<ApprovalState> versionRegressReport =
                JavaModelChecker.verify(new VersionRegressingSpec(new AgentActionSpec(), stepInvariantMethods));
        assertThat(versionRegressReport.passed()).isFalse();
        assertThat(versionRegressReport.violations())
                .anySatisfy(v -> {
                    assertThat(v.kind()).isEqualTo(Violation.Kind.STEP_INVARIANT);
                    assertThat(v.message()).doesNotContain("threw exception");
                    assertThat(v.prefix()).isNotNull();
                    assertThat(v.prefix().hasAction("regressVersion")).isTrue();
                });

        VerificationReport<WorldState> externalRegressReport =
                JavaModelChecker.verify(new ExternalStateRegressingSpec(
                        new AgentActionSystemSpec(), systemStepInvariantMethods));
        assertThat(externalRegressReport.passed()).isFalse();
        assertThat(externalRegressReport.violations())
                .anySatisfy(v -> {
                    assertThat(v.kind()).isEqualTo(Violation.Kind.STEP_INVARIANT);
                    assertThat(v.message()).doesNotContain("threw exception");
                    assertThat(v.prefix()).isNotNull();
                    assertThat(v.prefix().hasAction("regressFromRolledBack")).isTrue();
                });
    }

    @Test
    void workflowDispatchesAllApprovalEffectsAndPassesReplayer() {
        // Architectural verification for REQ-V2-BLD-005 & REQ-V2-BLD-006:
        // AgentActionWorkflowImpl must use sealed Outcome and TemporalEffectRunner / EffectDispatcher.
        JavaClasses temporalClasses = new ClassFileImporter()
                .importPackages("com.example.verified.temporal");
        List<JavaClass> wfImplFamily = temporalClasses.stream()
                .filter(c -> c.getName().equals(AgentActionWorkflowImpl.class.getName())
                        || c.getName().startsWith(AgentActionWorkflowImpl.class.getName() + "$"))
                .toList();
        assertThat(wfImplFamily).isNotEmpty();

        boolean referencesOutcome = wfImplFamily.stream()
                .flatMap(c -> c.getDirectDependenciesFromSelf().stream())
                .anyMatch(dep -> dep.getTargetClass().getName().startsWith(Outcome.class.getName()));
        boolean referencesEffectRunnerOrDispatcher = wfImplFamily.stream()
                .flatMap(c -> c.getDirectDependenciesFromSelf().stream())
                .anyMatch(dep -> dep.getTargetClass().isEquivalentTo(TemporalEffectRunner.class)
                        || dep.getTargetClass().isEquivalentTo(EffectDispatcher.class));

        assertThat(referencesOutcome)
                .as("REQ-V2-BLD-005: AgentActionWorkflowImpl must translate activity boundaries into sealed Outcome")
                .isTrue();
        assertThat(referencesEffectRunnerOrDispatcher)
                .as("REQ-V2-BLD-006: AgentActionWorkflowImpl must dispatch StepResult.effects() via TemporalEffectRunner / EffectDispatcher")
                .isTrue();

        VerificationReport<ApprovalState> verifiedReport =
                JavaModelChecker.verify(new AgentActionSpec());
        assertThat(verifiedReport.passed()).isTrue();

        // Scenario 1: abort_during_ambiguous_timeout_rollback (emits ExecuteTool, ProbeToolStatus, CompensateTool)
        {
            String workflowId = "v2-effect-rollback";
            String taskQueue = "v2-effect-rollback-queue";
            TestWorkflowEnvironment env = TestWorkflowEnvironment.newInstance();
            try {
                SimulatedToolActivitiesImpl activities = new SimulatedToolActivitiesImpl();
                activities.configureFaultMode(workflowId, FaultMode.TIMEOUT_AFTER_APPLY, 0L);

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

                AtomicBoolean abortSent = new AtomicBoolean(false);
                activities.setBeforeExecuteHook(workflowId, () -> {
                    if (abortSent.compareAndSet(false, true)) {
                        wf.operatorAbort();
                    }
                });

                WorkflowClient.start(
                        wf::run,
                        new ApprovalRequest("MIGRATE_PROD", "Rollback test", 60L, 60L, 0L));
                wf.humanApprove(Reviewer.ALICE, 1);
                wf.humanApprove(Reviewer.BOB, 1);

                ApprovalState finalState = WorkflowStub.fromTyped(wf).getResult(ApprovalState.class);
                TargetRecord rec = activities.getTargetRecord(workflowId);

                assertThat(finalState.phase()).isEqualTo(WorkflowPhase.RolledBack);
                assertThat(finalState.executedVersion()).isEqualTo(1);
                assertThat(rec.getExecuteCallCount()).isEqualTo(1);
                assertThat(rec.getProbeCallCount()).isEqualTo(1);
                assertThat(rec.getCompensateCallCount()).isEqualTo(1);
                assertThat(rec.getState()).isEqualTo(TargetState.RolledBack);

                assertConformsAndReplays(verifiedReport, env, workflowId, wf);
            } finally {
                env.close();
            }
        }

        // Scenario 2: CleanFailure (FaultMode.FAIL_CLEANLY)
        {
            String workflowId = "v2-outcome-clean-failure";
            String taskQueue = "v2-outcome-clean-failure-queue";
            TestWorkflowEnvironment env = TestWorkflowEnvironment.newInstance();
            try {
                SimulatedToolActivitiesImpl activities = new SimulatedToolActivitiesImpl();
                activities.configureFaultMode(workflowId, FaultMode.FAIL_CLEANLY, 0L);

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
                        new ApprovalRequest("DROP_TABLE", "Clean failure test", 60L, 60L, 0L));
                wf.humanApprove(Reviewer.ALICE, 1);
                wf.humanApprove(Reviewer.BOB, 1);

                ApprovalState finalState = WorkflowStub.fromTyped(wf).getResult(ApprovalState.class);
                TargetRecord rec = activities.getTargetRecord(workflowId);

                assertThat(finalState.phase()).isEqualTo(WorkflowPhase.Failed);
                assertThat(finalState.executedVersion()).isEqualTo(0);
                assertThat(rec.getState()).isEqualTo(TargetState.NotApplied);
                assertThat(rec.getExecuteCallCount()).isEqualTo(1);
                assertThat(rec.getProbeCallCount()).isZero();
                assertThat(rec.getCompensateCallCount()).isZero();

                assertConformsAndReplays(verifiedReport, env, workflowId, wf);
            } finally {
                env.close();
            }
        }

        // Scenario 3: AmbiguousTimeout (unapplied) -> ProbeToolStatus -> ExecuteTool retry -> Completed
        {
            String workflowId = "v2-outcome-ambiguous-not-applied";
            String taskQueue = "v2-outcome-ambiguous-not-applied-queue";
            TestWorkflowEnvironment env = TestWorkflowEnvironment.newInstance();
            try {
                SimulatedToolActivitiesImpl activities = new SimulatedToolActivitiesImpl();
                activities.configureFaultMode(
                        workflowId, FaultMode.TIMEOUT_BEFORE_APPLY_THEN_SUCCEED, 0L);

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
                        new ApprovalRequest("SCALE_DB", "Timeout-before-apply retry test", 60L, 60L, 0L));
                wf.humanApprove(Reviewer.BOB, 1);
                wf.humanApprove(Reviewer.ALICE, 1);

                ApprovalState finalState = WorkflowStub.fromTyped(wf).getResult(ApprovalState.class);
                TargetRecord rec = activities.getTargetRecord(workflowId);

                assertThat(finalState.phase()).isEqualTo(WorkflowPhase.Completed);
                assertThat(finalState.executedVersion()).isEqualTo(1);
                assertThat(finalState.attempts()).isEqualTo(2);
                assertThat(rec.getState()).isEqualTo(TargetState.Applied);
                assertThat(rec.getExecuteCallCount()).isEqualTo(2);
                assertThat(rec.getProbeCallCount()).isEqualTo(1);
                assertThat(rec.getCompensateCallCount()).isZero();

                assertConformsAndReplays(verifiedReport, env, workflowId, wf);
            } finally {
                env.close();
            }
        }

        // Scenario 4: ActivityFailure (TransientFailure) after external apply -> strictly single ProbeToolStatus -> Completed
        {
            String workflowId = "v2-outcome-activity-failure";
            String taskQueue = "v2-outcome-activity-failure-queue";
            TestWorkflowEnvironment env = TestWorkflowEnvironment.newInstance();
            try {
                SimulatedToolActivitiesImpl activities = new SimulatedToolActivitiesImpl();
                activities.configureExecuteThrowsAfterApply(workflowId, true);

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
                        new ApprovalRequest("WIRE_SETTLEMENT", "ActivityFailure test", 60L, 60L, 0L));
                wf.humanApprove(Reviewer.ALICE, 1);
                wf.humanApprove(Reviewer.BOB, 1);

                ApprovalState finalState = WorkflowStub.fromTyped(wf).getResult(ApprovalState.class);
                TargetRecord rec = activities.getTargetRecord(workflowId);

                assertThat(finalState.phase()).isEqualTo(WorkflowPhase.Completed);
                assertThat(finalState.executedVersion()).isEqualTo(1);
                assertThat(rec.getState()).isEqualTo(TargetState.Applied);
                assertThat(rec.getExecuteCallCount()).isEqualTo(1);
                assertThat(rec.getProbeCallCount())
                        .as("TransientFailure must invoke probeToolStatus strictly once (no pre-probing)")
                        .isEqualTo(1);
                assertThat(rec.getCompensateCallCount()).isZero();

                assertConformsAndReplays(verifiedReport, env, workflowId, wf);
            } finally {
                env.close();
            }
        }
    }

    private static List<ObservedStep<ApprovalState>> runConcreteBobFirstTrace() {
        String workflowId = "v2-sym-bob-first";
        String taskQueue = "v2-sym-bob-first-queue";
        TestWorkflowEnvironment env = TestWorkflowEnvironment.newInstance();
        try {
            SimulatedToolActivitiesImpl activities = new SimulatedToolActivitiesImpl();
            activities.configureFaultMode(workflowId, FaultMode.NORMAL, 0L);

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
                    new ApprovalRequest("DEPLOY_PATCH", "BOB approves first", 60L, 60L, 0L));
            wf.humanApprove(Reviewer.BOB, 1);
            wf.humanApprove(Reviewer.ALICE, 1);

            ApprovalState finalState = WorkflowStub.fromTyped(wf).getResult(ApprovalState.class);
            assertThat(finalState.phase()).isEqualTo(WorkflowPhase.Completed);
            return toObservedSteps(wf.getObservedTrace());
        } finally {
            env.close();
        }
    }

    private static void assertConformsAndReplays(
            VerificationReport<ApprovalState> verifiedReport,
            TestWorkflowEnvironment env,
            String workflowId,
            AgentActionWorkflow wf) {
        List<ObservedStep<ApprovalState>> steps = toObservedSteps(wf.getObservedTrace());
        TraceConformanceVerifier.ConformanceResult conformance =
                TraceConformanceVerifier.verify(verifiedReport.graph(), ApprovalState.initial(), steps);
        assertThat(conformance.valid())
                .as("Trace conformance failed for %s: %s", workflowId, conformance.message())
                .isTrue();

        WorkflowExecutionHistory history = env.getWorkflowClient().fetchHistory(workflowId);
        assertThat(history).isNotNull();
        assertThat(history.getEvents()).isNotEmpty();

        assertThatCode(() -> WorkflowReplayer.replayWorkflowExecution(
                        history, AgentActionWorkflowImpl.class))
                .as("WorkflowReplayer must replay %s with zero NonDeterministicException", workflowId)
                .doesNotThrowAnyException();
    }

    private static List<ObservedStep<ApprovalState>> toObservedSteps(
            List<ObservedTransition> transitions) {
        return transitions.stream()
                .map(t -> t.toObservedStep(MAPPER, ApprovalState.class, ApprovalEffect.class))
                .toList();
    }

    private static <S> boolean evaluateAllSpecStepInvariants(
            Object spec,
            List<Method> stepInvariantMethods,
            S prev,
            String action,
            S next) {
        try {
            for (Method m : stepInvariantMethods) {
                m.setAccessible(true);
                Object res = m.getParameterCount() == 3
                        ? m.invoke(spec, prev, action, next)
                        : m.invoke(spec, prev, next);
                if (Boolean.FALSE.equals(res)) {
                    return false;
                }
            }
            return true;
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException("Failed invoking @StepInvariant on " + spec.getClass().getSimpleName(), e);
        }
    }

    @VerifiedWorkflow(name = "MutatedVersionRegress")
    static final class VersionRegressingSpec {
        private final AgentActionSpec delegate;
        private final List<Method> stepInvariants;

        VersionRegressingSpec(AgentActionSpec delegate, List<Method> stepInvariants) {
            this.delegate = delegate;
            this.stepInvariants = stepInvariants;
        }

        @InitialState
        public ApprovalState initialState() {
            return new ApprovalState(
                    WorkflowPhase.PendingReview, 2, Set.of(), false, 0, 0);
        }

        @Action
        public StepResult<ApprovalState, Effect> regressVersion(ApprovalState s) {
            if (s.version() <= 1) {
                return StepResult.disabled();
            }
            ApprovalState regressed = new ApprovalState(
                    s.phase(),
                    s.version() - 1,
                    s.approvals(),
                    s.abortRequested(),
                    s.executedVersion(),
                    s.attempts());
            return StepResult.of(regressed, "sabotage: decrement version");
        }

        @StepInvariant("Delegates to AgentActionSpec @StepInvariant methods")
        public boolean delegateStepInvariants(ApprovalState prev, String action, ApprovalState next) {
            return evaluateAllSpecStepInvariants(delegate, stepInvariants, prev, action, next);
        }
    }

    @VerifiedWorkflow(name = "MutatedExternalRegress")
    static final class ExternalStateRegressingSpec {
        private final AgentActionSystemSpec delegate;
        private final List<Method> stepInvariants;

        ExternalStateRegressingSpec(AgentActionSystemSpec delegate, List<Method> stepInvariants) {
            this.delegate = delegate;
            this.stepInvariants = stepInvariants;
        }

        @InitialState
        public WorldState initialState() {
            return new WorldState(
                    new ApprovalState(
                            WorkflowPhase.RolledBack,
                            1,
                            Set.of(Reviewer.ALICE, Reviewer.BOB),
                            true,
                            1,
                            1),
                    ExternalState.RolledBack,
                    1);
        }

        @Action
        public StepResult<WorldState, Effect> regressFromRolledBack(WorldState w) {
            if (w.remoteState() != ExternalState.RolledBack) {
                return StepResult.disabled();
            }
            WorldState regressed = new WorldState(
                    new ApprovalState(
                            WorkflowPhase.Completed,
                            w.workflow().version(),
                            w.workflow().approvals(),
                            false,
                            w.workflow().executedVersion(),
                            w.workflow().attempts()),
                    ExternalState.Applied,
                    w.remoteAppliedVersion());
            return StepResult.of(regressed, "sabotage: regress remoteState from RolledBack");
        }

        @StepInvariant("Delegates to AgentActionSystemSpec @StepInvariant methods")
        public boolean delegateStepInvariants(WorldState prev, String action, WorldState next) {
            return evaluateAllSpecStepInvariants(delegate, stepInvariants, prev, action, next);
        }
    }
}
