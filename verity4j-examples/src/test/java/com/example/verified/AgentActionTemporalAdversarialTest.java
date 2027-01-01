package com.example.verified;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.example.verified.spec.AgentActionSpec;
import com.example.verified.spec.AgentActionSystemSpec;
import com.example.verified.spec.ApprovalEffect;
import com.example.verified.spec.ApprovalState;
import com.example.verified.spec.ExternalState;
import com.example.verified.spec.Reviewer;
import com.example.verified.spec.WorkflowPhase;
import com.example.verified.spec.WorldState;
import com.example.verified.temporal.AgentActionConformanceDriver;
import com.example.verified.temporal.AgentActionWorkflow;
import com.example.verified.temporal.AgentActionWorkflowImpl;
import com.example.verified.temporal.ApprovalRequest;
import com.example.verified.temporal.SimulatedToolActivitiesImpl;
import com.example.verified.temporal.SimulatedToolActivitiesImpl.FaultMode;
import com.example.verified.temporal.SimulatedToolActivitiesImpl.TargetRecord;
import com.example.verified.temporal.SimulatedToolActivitiesImpl.TargetState;
import com.example.verified.temporal.ToolCallResult;
import com.example.verified.temporal.ToolExecutionActivities;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.temporal.activity.ActivityOptions;
import io.temporal.client.WorkflowClient;
import io.temporal.client.WorkflowNotFoundException;
import io.temporal.client.WorkflowOptions;
import io.temporal.client.WorkflowStub;
import io.temporal.common.RetryOptions;
import io.temporal.common.WorkflowExecutionHistory;
import io.temporal.testing.TestWorkflowEnvironment;
import io.temporal.testing.WorkflowReplayer;
import io.temporal.worker.Worker;
import io.temporal.workflow.Workflow;
import io.verity4j.core.effect.ObservedStep;
import io.verity4j.core.engine.JavaModelChecker;
import io.verity4j.core.engine.TraceConformanceVerifier;
import io.verity4j.core.engine.VerificationReport;
import io.verity4j.temporal.ObservedTransition;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;

/**
 * Deep adversarial Temporal runtime, replay determinism, concurrency, retry-split,
 * trace-corruption, and anti-vacuous mutation (M8) tests covering
 * REQ-TEMP-003, ADV-TEMP-01..06, GATE-07, and GATE-08.
 */
class AgentActionTemporalAdversarialTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    // -------------------------------------------------------------------------
    // ADV-TEMP-01 & GATE-07: Deterministic History Replay via WorkflowReplayer
    // -------------------------------------------------------------------------

    @Test
    void replaysRecordedHistoryDeterministically() throws Exception {
        VerificationReport<ApprovalState> report = JavaModelChecker.verify(new AgentActionSpec());
        assertThat(report.passed()).isTrue();

        String workflowId = "adv-replay-rollback";
        String taskQueue = "adv-replay-queue";

        TestWorkflowEnvironment testEnv = TestWorkflowEnvironment.newInstance();
        try {
            SimulatedToolActivitiesImpl activities = new SimulatedToolActivitiesImpl();
            activities.configureFaultMode(workflowId, FaultMode.TIMEOUT_AFTER_APPLY, 0L);

            Worker worker = testEnv.newWorker(taskQueue);
            worker.registerWorkflowImplementationTypes(AgentActionWorkflowImpl.class);
            worker.registerActivitiesImplementations(activities);
            testEnv.start();

            AgentActionWorkflow wf = testEnv.getWorkflowClient().newWorkflowStub(
                    AgentActionWorkflow.class,
                    WorkflowOptions.newBuilder()
                            .setTaskQueue(taskQueue)
                            .setWorkflowId(workflowId)
                            .build());

            AtomicBoolean abortHookFired = new AtomicBoolean(false);
            activities.setBeforeExecuteHook(workflowId, () -> {
                if (abortHookFired.compareAndSet(false, true)) {
                    wf.operatorAbort();
                }
            });

            WorkflowClient.start(
                    wf::run,
                    new ApprovalRequest("DROP_TABLE", "Drop obsolete staging table", 60L, 60L, 0L));
            wf.humanApprove(Reviewer.ALICE, 1);
            wf.humanApprove(Reviewer.BOB, 1);

            ApprovalState finalState = WorkflowStub.fromTyped(wf).getResult(ApprovalState.class);
            assertThat(finalState.phase()).isEqualTo(WorkflowPhase.RolledBack);
            assertThat(finalState.executedVersion()).isEqualTo(1);
            assertThat(finalState.abortRequested()).isTrue();
            assertThat(activities.getTargetRecord(workflowId).getState())
                    .isEqualTo(TargetState.RolledBack);

            List<ObservedStep<ApprovalState>> steps = toObservedSteps(wf.getObservedTrace());
            TraceConformanceVerifier.ConformanceResult conformance =
                    TraceConformanceVerifier.verify(report.graph(), ApprovalState.initial(), steps);
            assertThat(conformance.valid())
                    .as("Recorded rollback trace must conform to StateGraph: %s", conformance.message())
                    .isTrue();

            WorkflowExecutionHistory history = testEnv.getWorkflowClient().fetchHistory(workflowId);
            assertThat(history).isNotNull();
            assertThat(history.getEvents()).isNotEmpty();

            assertThatCode(() -> WorkflowReplayer.replayWorkflowExecution(
                            history, AgentActionWorkflowImpl.class))
                    .as("WorkflowReplayer must replay full rollback history with zero NonDeterministicException")
                    .doesNotThrowAnyException();
        } finally {
            testEnv.close();
        }
    }

    // -------------------------------------------------------------------------
    // ADV-TEMP-02: Concurrent Signal Race (operatorAbort vs Quorum humanApprove)
    // -------------------------------------------------------------------------

    @Test
    void concurrentAbortAndQuorumApproveSignalRace() throws Exception {
        AgentActionSpec spec = new AgentActionSpec();
        AgentActionSystemSpec sysSpec = new AgentActionSystemSpec();
        VerificationReport<ApprovalState> report = JavaModelChecker.verify(spec);
        assertThat(report.passed()).isTrue();

        FaultMode[] raceModes = {
            FaultMode.NORMAL,
            FaultMode.TIMEOUT_AFTER_APPLY,
            FaultMode.TIMEOUT_BEFORE_APPLY,
            FaultMode.FAIL_CLEANLY,
            FaultMode.NORMAL
        };

        for (int iter = 0; iter < 5; iter++) {
            String workflowId = "adv-signal-race-" + iter;
            String taskQueue = "adv-signal-race-queue-" + iter;
            TestWorkflowEnvironment testEnv = TestWorkflowEnvironment.newInstance();
            ExecutorService pool = Executors.newFixedThreadPool(2);
            try {
                SimulatedToolActivitiesImpl activities = new SimulatedToolActivitiesImpl();
                activities.configureFaultMode(workflowId, raceModes[iter], 0L);

                Worker worker = testEnv.newWorker(taskQueue);
                worker.registerWorkflowImplementationTypes(AgentActionWorkflowImpl.class);
                worker.registerActivitiesImplementations(activities);
                testEnv.start();

                AgentActionWorkflow wf = testEnv.getWorkflowClient().newWorkflowStub(
                        AgentActionWorkflow.class,
                        WorkflowOptions.newBuilder()
                                .setTaskQueue(taskQueue)
                                .setWorkflowId(workflowId)
                                .build());

                WorkflowClient.start(
                        wf::run,
                        new ApprovalRequest("SCALE_CLUSTER", "Scale prod nodes", 60L, 60L, 0L));
                wf.humanApprove(Reviewer.ALICE, 1);
                // Ensure ALICE approval has been processed before firing the concurrent race
                assertThat(wf.getState().approvals()).contains(Reviewer.ALICE);

                CountDownLatch ready = new CountDownLatch(2);
                CountDownLatch go = new CountDownLatch(1);

                Future<?> bobFuture = pool.submit(() -> {
                    ready.countDown();
                    awaitLatch(go);
                    sendSignalSafely(() -> wf.humanApprove(Reviewer.BOB, 1));
                });
                Future<?> abortFuture = pool.submit(() -> {
                    ready.countDown();
                    awaitLatch(go);
                    sendSignalSafely(wf::operatorAbort);
                });

                assertThat(ready.await(5, TimeUnit.SECONDS)).isTrue();
                go.countDown();

                bobFuture.get(15, TimeUnit.SECONDS);
                abortFuture.get(15, TimeUnit.SECONDS);

                ApprovalState finalState = WorkflowStub.fromTyped(wf).getResult(ApprovalState.class);
                assertThat(finalState.phase())
                        .as("iteration %d must terminate in a valid race outcome", iter)
                        .isIn(
                                WorkflowPhase.Aborted,
                                WorkflowPhase.RolledBack,
                                WorkflowPhase.Completed,
                                WorkflowPhase.Failed);

                TargetRecord rec = activities.getTargetRecord(workflowId);
                WorldState finalWorld = new WorldState(
                        finalState,
                        AgentActionConformanceDriver.toExternalState(rec.getState()),
                        rec.getAppliedVersion());
                assertThat(spec.attemptsWithinBudget(finalState)).isTrue();
                assertThat(sysSpec.noExecutionWithoutCurrentQuorum(finalWorld)).isTrue();
                assertThat(sysSpec.noDoubleExecution(finalWorld)).isTrue();
                assertThat(sysSpec.externalConsistencyAndConvergence(finalWorld))
                        .as("iteration %d WorldState consistency failed: %s", iter, finalWorld)
                        .isTrue();
                assertThat(sysSpec.abortRespected(finalWorld)).isTrue();

                List<ObservedStep<ApprovalState>> steps = toObservedSteps(wf.getObservedTrace());
                TraceConformanceVerifier.ConformanceResult conformance =
                        TraceConformanceVerifier.verify(report.graph(), ApprovalState.initial(), steps);
                assertThat(conformance.valid())
                        .as("iteration %d trace conformance failed: %s", iter, conformance.message())
                        .isTrue();
            } finally {
                pool.shutdownNow();
                testEnv.close();
            }
        }
    }

    // -------------------------------------------------------------------------
    // ADV-TEMP-03: Timer-vs-Signal Exact Boundary
    // -------------------------------------------------------------------------

    @Test
    void timerVsSignalExactBoundary() {
        VerificationReport<ApprovalState> report = JavaModelChecker.verify(new AgentActionSpec());
        assertThat(report.passed()).isTrue();

        // (a) Escalation timer fires -> Escalated -> SEC_ONCALL + ALICE reach quorum and complete
        TestWorkflowEnvironment envA = TestWorkflowEnvironment.newInstance();
        try {
            String wfIdA = "adv-timer-boundary-a";
            String queueA = "adv-timer-boundary-queue-a";
            SimulatedToolActivitiesImpl activitiesA = new SimulatedToolActivitiesImpl();
            activitiesA.configureFaultMode(wfIdA, FaultMode.NORMAL, 0L);

            Worker workerA = envA.newWorker(queueA);
            workerA.registerWorkflowImplementationTypes(AgentActionWorkflowImpl.class);
            workerA.registerActivitiesImplementations(activitiesA);
            envA.start();

            AgentActionWorkflow wfA = envA.getWorkflowClient().newWorkflowStub(
                    AgentActionWorkflow.class,
                    WorkflowOptions.newBuilder()
                            .setTaskQueue(queueA)
                            .setWorkflowId(wfIdA)
                            .build());

            WorkflowClient.start(
                    wfA::run,
                    new ApprovalRequest("FAILOVER_DB", "Promote standby replica", 60L, 120L, 0L));

            envA.sleep(Duration.ofSeconds(65));
            assertThat(wfA.getState().phase()).isEqualTo(WorkflowPhase.Escalated);

            wfA.humanApprove(Reviewer.SEC_ONCALL, 1);
            wfA.humanApprove(Reviewer.ALICE, 1);

            ApprovalState finalA = WorkflowStub.fromTyped(wfA).getResult(ApprovalState.class);
            assertThat(finalA.phase()).isEqualTo(WorkflowPhase.Completed);
            assertThat(finalA.executedVersion()).isEqualTo(1);
            assertThat(activitiesA.getTargetRecord(wfIdA).getState()).isEqualTo(TargetState.Applied);
            assertThat(finalA.approvals()).containsExactlyInAnyOrder(Reviewer.SEC_ONCALL, Reviewer.ALICE);

            List<ObservedStep<ApprovalState>> stepsA = toObservedSteps(wfA.getObservedTrace());
            assertThat(stepsA).anyMatch(s -> "escalationTimerFired".equals(s.actionName()));
            TraceConformanceVerifier.ConformanceResult confA =
                    TraceConformanceVerifier.verify(report.graph(), ApprovalState.initial(), stepsA);
            assertThat(confA.valid()).as("Part (a) conformance: %s", confA.message()).isTrue();
        } finally {
            envA.close();
        }

        // (b) agentAmendPlan interleaved with stale humanApprove(BOB, 1) right before escalation fires
        TestWorkflowEnvironment envB = TestWorkflowEnvironment.newInstance();
        try {
            String wfIdB = "adv-timer-boundary-b";
            String queueB = "adv-timer-boundary-queue-b";
            SimulatedToolActivitiesImpl activitiesB = new SimulatedToolActivitiesImpl();
            activitiesB.configureFaultMode(wfIdB, FaultMode.NORMAL, 0L);

            Worker workerB = envB.newWorker(queueB);
            workerB.registerWorkflowImplementationTypes(AgentActionWorkflowImpl.class);
            workerB.registerActivitiesImplementations(activitiesB);
            envB.start();

            AgentActionWorkflow wfB = envB.getWorkflowClient().newWorkflowStub(
                    AgentActionWorkflow.class,
                    WorkflowOptions.newBuilder()
                            .setTaskQueue(queueB)
                            .setWorkflowId(wfIdB)
                            .build());

            WorkflowClient.start(
                    wfB::run,
                    new ApprovalRequest("UPDATE_FIREWALL", "Open ingress rule v1", 60L, 120L, 0L));
            wfB.humanApprove(Reviewer.ALICE, 1);
            assertThat(wfB.getState().approvals()).containsExactly(Reviewer.ALICE);

            // Advance right up to the escalation boundary (59s < 60s)
            envB.sleep(Duration.ofSeconds(59));
            assertThat(wfB.getState().phase()).isEqualTo(WorkflowPhase.PendingReview);

            // Amend plan to v2 and immediately deliver a stale v1 BOB click before escalation fires
            wfB.agentAmendPlan("Tightened ingress rule v2");
            wfB.humanApprove(Reviewer.BOB, 1);

            ApprovalState afterStale = wfB.getState();
            assertThat(afterStale.version()).isEqualTo(2);
            assertThat(afterStale.phase()).isEqualTo(WorkflowPhase.PendingReview);
            assertThat(afterStale.approvals()).isEmpty();

            // Now cross the escalation timer boundary and finish cleanly on v2
            envB.sleep(Duration.ofSeconds(65));
            ApprovalState escalatedV2 = wfB.getState();
            assertThat(escalatedV2.phase()).isEqualTo(WorkflowPhase.Escalated);
            assertThat(escalatedV2.version()).isEqualTo(2);
            assertThat(escalatedV2.approvals()).isEmpty();

            wfB.humanApprove(Reviewer.SEC_ONCALL, 2);
            wfB.humanApprove(Reviewer.ALICE, 2);

            ApprovalState finalB = WorkflowStub.fromTyped(wfB).getResult(ApprovalState.class);
            assertThat(finalB.phase()).isEqualTo(WorkflowPhase.Completed);
            assertThat(finalB.version()).isEqualTo(2);
            assertThat(finalB.executedVersion()).isEqualTo(2);

            List<ObservedStep<ApprovalState>> stepsB = toObservedSteps(wfB.getObservedTrace());
            // Stale v1 approval must NEVER have triggered Executing
            assertThat(stepsB)
                    .noneMatch(s -> s.resultingState().phase() == WorkflowPhase.Executing
                            && s.resultingState().executedVersion() == 1);
            assertThat(stepsB).anyMatch(s -> "agentAmendPlan".equals(s.actionName()));

            TraceConformanceVerifier.ConformanceResult confB =
                    TraceConformanceVerifier.verify(report.graph(), ApprovalState.initial(), stepsB);
            assertThat(confB.valid()).as("Part (b) conformance: %s", confB.message()).isTrue();
        } finally {
            envB.close();
        }
    }

    // -------------------------------------------------------------------------
    // REQ-TEMP-003 & ADV-TEMP-04: executeTool NEVER Auto-Retries
    // -------------------------------------------------------------------------

    @Test
    void executeToolNeverAutoRetriesOnTimeoutOrFailure() {
        VerificationReport<ApprovalState> report = JavaModelChecker.verify(new AgentActionSpec());
        assertThat(report.passed()).isTrue();

        String workflowId = "adv-no-auto-retry-exec";
        String taskQueue = "adv-no-auto-retry-queue";

        TestWorkflowEnvironment testEnv = TestWorkflowEnvironment.newInstance();
        try {
            SimulatedToolActivitiesImpl activities = new SimulatedToolActivitiesImpl();
            activities.configureExecuteThrowsAfterApply(workflowId, true);

            Worker worker = testEnv.newWorker(taskQueue);
            worker.registerWorkflowImplementationTypes(AgentActionWorkflowImpl.class);
            worker.registerActivitiesImplementations(activities);
            testEnv.start();

            AgentActionWorkflow wf = testEnv.getWorkflowClient().newWorkflowStub(
                    AgentActionWorkflow.class,
                    WorkflowOptions.newBuilder()
                            .setTaskQueue(taskQueue)
                            .setWorkflowId(workflowId)
                            .build());

            WorkflowClient.start(
                    wf::run,
                    new ApprovalRequest("WIRE_TRANSFER", "Execute settlement transfer", 60L, 60L, 0L));
            wf.humanApprove(Reviewer.ALICE, 1);
            wf.humanApprove(Reviewer.BOB, 1);

            ApprovalState finalState = WorkflowStub.fromTyped(wf).getResult(ApprovalState.class);
            TargetRecord record = activities.getTargetRecord(workflowId);

            assertThat(record.getExecuteCallCount())
                    .as("executeTool must use maximumAttempts=1 and never auto-retry")
                    .isEqualTo(1);
            assertThat(record.getProbeCallCount())
                    .as("executeTool failure must probe strictly once (zero pre-probing)")
                    .isEqualTo(1);
            assertThat(record.getState()).isEqualTo(TargetState.Applied);
            assertThat(finalState.phase()).isEqualTo(WorkflowPhase.Completed);
            assertThat(finalState.executedVersion()).isEqualTo(1);

            List<ObservedStep<ApprovalState>> steps = toObservedSteps(wf.getObservedTrace());
            TraceConformanceVerifier.ConformanceResult conformance =
                    TraceConformanceVerifier.verify(report.graph(), ApprovalState.initial(), steps);
            assertThat(conformance.valid())
                    .as("Trace after executeTool failure+probe must conform: %s", conformance.message())
                    .isTrue();
        } finally {
            testEnv.close();
        }
    }

    // -------------------------------------------------------------------------
    // REQ-TEMP-003 & ADV-TEMP-05: probeToolStatus & compensateTool Auto-Retry
    // -------------------------------------------------------------------------

    @Test
    void probeAndCompensateSurviveTransientTransportFailures() {
        VerificationReport<ApprovalState> report = JavaModelChecker.verify(new AgentActionSpec());
        assertThat(report.passed()).isTrue();

        String workflowId = "adv-transient-probe-compensate";
        String taskQueue = "adv-transient-probe-compensate-queue";

        TestWorkflowEnvironment testEnv = TestWorkflowEnvironment.newInstance();
        try {
            SimulatedToolActivitiesImpl activities = new SimulatedToolActivitiesImpl();
            activities.configureFaultMode(workflowId, FaultMode.TIMEOUT_AFTER_APPLY, 0L);
            activities.configureTransientProbeFailures(workflowId, 2);
            activities.configureTransientCompensateFailures(workflowId, 2);

            Worker worker = testEnv.newWorker(taskQueue);
            worker.registerWorkflowImplementationTypes(AgentActionWorkflowImpl.class);
            worker.registerActivitiesImplementations(activities);
            testEnv.start();

            AgentActionWorkflow wf = testEnv.getWorkflowClient().newWorkflowStub(
                    AgentActionWorkflow.class,
                    WorkflowOptions.newBuilder()
                            .setTaskQueue(taskQueue)
                            .setWorkflowId(workflowId)
                            .build());

            AtomicBoolean abortHookFired = new AtomicBoolean(false);
            activities.setBeforeExecuteHook(workflowId, () -> {
                if (abortHookFired.compareAndSet(false, true)) {
                    wf.operatorAbort();
                }
            });

            WorkflowClient.start(
                    wf::run,
                    new ApprovalRequest("MIGRATE_SCHEMA", "Apply online schema change", 60L, 60L, 0L));
            wf.humanApprove(Reviewer.ALICE, 1);
            wf.humanApprove(Reviewer.BOB, 1);

            ApprovalState finalState = WorkflowStub.fromTyped(wf).getResult(ApprovalState.class);
            TargetRecord record = activities.getTargetRecord(workflowId);

            assertThat(record.getExecuteCallCount()).isEqualTo(1);
            assertThat(record.getProbeCallCount())
                    .as("probeToolStatus must retry through 2 transient failures and succeed on attempt 3")
                    .isEqualTo(3);
            assertThat(record.getCompensateCallCount())
                    .as("compensateTool must retry through 2 transient failures and succeed on attempt 3")
                    .isEqualTo(3);
            assertThat(record.getState()).isEqualTo(TargetState.RolledBack);

            assertThat(finalState.phase()).isEqualTo(WorkflowPhase.RolledBack);
            assertThat(finalState.executedVersion()).isEqualTo(1);
            assertThat(finalState.abortRequested()).isTrue();

            List<ObservedStep<ApprovalState>> steps = toObservedSteps(wf.getObservedTrace());
            TraceConformanceVerifier.ConformanceResult conformance =
                    TraceConformanceVerifier.verify(report.graph(), ApprovalState.initial(), steps);
            assertThat(conformance.valid())
                    .as("Trace after transient probe+compensate retries must conform: %s",
                            conformance.message())
                    .isTrue();
        } finally {
            testEnv.close();
        }
    }

    // -------------------------------------------------------------------------
    // ADV-TEMP-06: Five-Mode Trace Corruption Suite on Real Temporal Trace
    // -------------------------------------------------------------------------

    @Test
    void traceConformanceRejectsAllFiveCorruptionModesOnRealTemporalTrace() {
        VerificationReport<ApprovalState> report = JavaModelChecker.verify(new AgentActionSpec());
        assertThat(report.passed()).isTrue();

        String workflowId = "adv-five-corruptions";
        String taskQueue = "adv-five-corruptions-queue";

        TestWorkflowEnvironment testEnv = TestWorkflowEnvironment.newInstance();
        List<ObservedStep<ApprovalState>> realSteps;
        try {
            SimulatedToolActivitiesImpl activities = new SimulatedToolActivitiesImpl();
            activities.configureFaultMode(workflowId, FaultMode.NORMAL, 0L);

            Worker worker = testEnv.newWorker(taskQueue);
            worker.registerWorkflowImplementationTypes(AgentActionWorkflowImpl.class);
            worker.registerActivitiesImplementations(activities);
            testEnv.start();

            AgentActionWorkflow wf = testEnv.getWorkflowClient().newWorkflowStub(
                    AgentActionWorkflow.class,
                    WorkflowOptions.newBuilder()
                            .setTaskQueue(taskQueue)
                            .setWorkflowId(workflowId)
                            .build());

            WorkflowClient.start(
                    wf::run,
                    new ApprovalRequest("GRANT_IAM_ROLE", "Grant temporary admin", 60L, 60L, 0L));
            wf.humanApprove(Reviewer.ALICE, 1);
            wf.humanApprove(Reviewer.BOB, 1);

            ApprovalState finalState = WorkflowStub.fromTyped(wf).getResult(ApprovalState.class);
            assertThat(finalState.phase()).isEqualTo(WorkflowPhase.Completed);

            realSteps = toObservedSteps(wf.getObservedTrace());
        } finally {
            testEnv.close();
        }

        assertThat(realSteps).hasSizeGreaterThanOrEqualTo(3);

        // Positive baseline: authentic Temporal trace passes
        TraceConformanceVerifier.ConformanceResult baseline =
                TraceConformanceVerifier.verify(report.graph(), ApprovalState.initial(), realSteps);
        assertThat(baseline.valid()).isTrue();
        assertThat(baseline.validatedSteps()).isEqualTo(realSteps.size());

        // Corruption 1: Swap steps 0 & 1 -> fails at step 0
        List<ObservedStep<ApprovalState>> swapped = new ArrayList<>(realSteps);
        ObservedStep<ApprovalState> s0 = swapped.get(0);
        swapped.set(0, swapped.get(1));
        swapped.set(1, s0);
        TraceConformanceVerifier.ConformanceResult res1 =
                TraceConformanceVerifier.verify(report.graph(), ApprovalState.initial(), swapped);
        assertThat(res1.valid()).isFalse();
        assertThat(res1.validatedSteps()).isEqualTo(0);
        assertThat(res1.message()).contains("Step 0");

        // Corruption 2: Remove step 1 -> fails at step 1
        List<ObservedStep<ApprovalState>> removed = new ArrayList<>(realSteps);
        removed.remove(1);
        TraceConformanceVerifier.ConformanceResult res2 =
                TraceConformanceVerifier.verify(report.graph(), ApprovalState.initial(), removed);
        assertThat(res2.valid()).isFalse();
        assertThat(res2.validatedSteps()).isEqualTo(1);
        assertThat(res2.message()).contains("Step 1");

        // Corruption 3: Replace initialState with version = 2 -> fails at step 0 (initial state mismatch)
        ApprovalState wrongInitial = new ApprovalState(
                WorkflowPhase.PendingReview,
                2,
                Set.of(),
                false,
                0,
                0);
        TraceConformanceVerifier.ConformanceResult res3 =
                TraceConformanceVerifier.verify(report.graph(), wrongInitial, realSteps);
        assertThat(res3.valid()).isFalse();
        assertThat(res3.validatedSteps()).isEqualTo(0);
        assertThat(res3.message()).contains("Step 0");

        // Corruption 4: Flip abortRequested on final step -> fails at last index
        int lastIdx = realSteps.size() - 1;
        List<ObservedStep<ApprovalState>> flippedFinal = new ArrayList<>(realSteps);
        ObservedStep<ApprovalState> origLast = flippedFinal.get(lastIdx);
        ApprovalState origLastState = origLast.resultingState();
        ApprovalState flippedState = new ApprovalState(
                origLastState.phase(),
                origLastState.version(),
                origLastState.approvals(),
                !origLastState.abortRequested(),
                origLastState.executedVersion(),
                origLastState.attempts());
        flippedFinal.set(
                lastIdx,
                ObservedStep.of(
                        origLast.actionName(),
                        origLast.args(),
                        flippedState,
                        origLast.note()));
        TraceConformanceVerifier.ConformanceResult res4 =
                TraceConformanceVerifier.verify(report.graph(), ApprovalState.initial(), flippedFinal);
        assertThat(res4.valid()).isFalse();
        assertThat(res4.validatedSteps()).isEqualTo(lastIdx);
        assertThat(res4.message()).contains("Step " + lastIdx);

        // Corruption 5: Spoof actionName on step 0 to "operatorAbort" keeping states unchanged -> fails at step 0
        List<ObservedStep<ApprovalState>> spoofedAction = new ArrayList<>(realSteps);
        ObservedStep<ApprovalState> origFirst = spoofedAction.get(0);
        spoofedAction.set(
                0,
                ObservedStep.of(
                        "operatorAbort",
                        origFirst.args(),
                        origFirst.resultingState(),
                        origFirst.note()));
        TraceConformanceVerifier.ConformanceResult res5 =
                TraceConformanceVerifier.verify(report.graph(), ApprovalState.initial(), spoofedAction);
        assertThat(res5.valid()).isFalse();
        assertThat(res5.validatedSteps()).isEqualTo(0);
        assertThat(res5.message()).contains("Step 0");
    }

    // -------------------------------------------------------------------------
    // M8 & GATE-08: Anti-Vacuous Mutation Proof for executeTool Retry Split
    // -------------------------------------------------------------------------

    @Test
    void mutationM8ExecuteToolRetriesBrokenCaughtByStrictCounter() {
        // Control A: Production AgentActionWorkflowImpl enforces executeTool maximumAttempts == 1
        TransientCountingToolActivities prodActivities = new TransientCountingToolActivities(2);
        TestWorkflowEnvironment prodEnv = TestWorkflowEnvironment.newInstance();
        try {
            String queue = "m8-prod-queue";
            Worker worker = prodEnv.newWorker(queue);
            worker.registerWorkflowImplementationTypes(AgentActionWorkflowImpl.class);
            worker.registerActivitiesImplementations(prodActivities);
            prodEnv.start();

            AgentActionWorkflow wf = prodEnv.getWorkflowClient().newWorkflowStub(
                    AgentActionWorkflow.class,
                    WorkflowOptions.newBuilder()
                            .setTaskQueue(queue)
                            .setWorkflowId("m8-prod-wf")
                            .build());

            WorkflowClient.start(
                    wf::run,
                    new ApprovalRequest("TRANSFER_FUNDS", "Prod non-retry check", 60L, 60L, 0L));
            wf.humanApprove(Reviewer.ALICE, 1);
            wf.humanApprove(Reviewer.BOB, 1);

            ApprovalState finalState = WorkflowStub.fromTyped(wf).getResult(ApprovalState.class);
            assertThat(finalState.phase()).isEqualTo(WorkflowPhase.Completed);
            assertThat(prodActivities.executeCalls.get())
                    .as("Production AgentActionWorkflowImpl must call executeTool exactly once")
                    .isEqualTo(1);
            assertThat(prodActivities.probeCalls.get())
                    .as("Production AgentActionWorkflowImpl must probe strictly once after executeTool failure")
                    .isEqualTo(1);
        } finally {
            prodEnv.close();
        }

        // Control B (Sabotage M8): Sabotaged workflow with executeTool maximumAttempts == 3
        // triggers 3 executeTool calls and is caught by the strict == 1 counter oracle!
        TransientCountingToolActivities sabotagedActivities = new TransientCountingToolActivities(2);
        TestWorkflowEnvironment sabotagedEnv = TestWorkflowEnvironment.newInstance();
        try {
            String queue = "m8-sabotaged-queue";
            Worker worker = sabotagedEnv.newWorker(queue);
            worker.registerWorkflowImplementationTypes(SabotagedExecuteRetryWorkflowImpl.class);
            worker.registerActivitiesImplementations(sabotagedActivities);
            sabotagedEnv.start();

            AgentActionWorkflow sabotagedWf = sabotagedEnv.getWorkflowClient().newWorkflowStub(
                    AgentActionWorkflow.class,
                    WorkflowOptions.newBuilder()
                            .setTaskQueue(queue)
                            .setWorkflowId("m8-sabotaged-wf")
                            .build());

            WorkflowClient.start(
                    sabotagedWf::run,
                    new ApprovalRequest("TRANSFER_FUNDS", "M8 sabotaged retry check", 60L, 60L, 0L));
            sabotagedWf.humanApprove(Reviewer.ALICE, 1);
            sabotagedWf.humanApprove(Reviewer.BOB, 1);

            WorkflowStub.fromTyped(sabotagedWf).getResult(ApprovalState.class);

            int observedExecuteCalls = sabotagedActivities.executeCalls.get();
            assertThat(observedExecuteCalls)
                    .as("Sabotaged M8 workflow with maximumAttempts=3 must execute 3 times")
                    .isEqualTo(3);

            assertThatThrownBy(() -> assertThat(observedExecuteCalls).isEqualTo(1))
                    .as("Strict executeCalls == 1 oracle MUST kill M8 sabotage (3 != 1)")
                    .isInstanceOf(AssertionError.class);
        } finally {
            sabotagedEnv.close();
        }
    }

    /**
     * Test-only activity double that records Applied on first call, throws transiently
     * for {@code transientFailures} calls, and counts every invocation.
     */
    static final class TransientCountingToolActivities implements ToolExecutionActivities {
        private final int transientFailures;
        private final AtomicInteger executeCalls = new AtomicInteger(0);
        private final AtomicInteger probeCalls = new AtomicInteger(0);
        private final AtomicBoolean applied = new AtomicBoolean(false);

        TransientCountingToolActivities(int transientFailures) {
            this.transientFailures = transientFailures;
        }

        @Override
        public ToolCallResult executeTool(
                String workflowId,
                String actionType,
                String planDescription,
                int version,
                int attempt,
                String idempotencyKey) {
            int call = executeCalls.incrementAndGet();
            applied.set(true);
            if (call <= transientFailures) {
                throw new RuntimeException("Simulated transient executeTool failure on call " + call);
            }
            return new ToolCallResult(ToolCallResult.Outcome.SUCCEEDED);
        }

        @Override
        public boolean probeToolStatus(String workflowId, String idempotencyKey) {
            probeCalls.incrementAndGet();
            return applied.get();
        }

        @Override
        public void compensateTool(String workflowId, String idempotencyKey) {
            applied.set(false);
        }
    }

    /**
     * Test-only M8 sabotaged workflow variant that erroneously configures
     * {@code RetryOptions.maximumAttempts = 3} on {@code executeTool}.
     */
    public static class SabotagedExecuteRetryWorkflowImpl implements AgentActionWorkflow {

        private final AgentActionSpec spec = new AgentActionSpec();
        private ApprovalState state = spec.initialState();
        private String description = "";

        private final ToolExecutionActivities sabotagedExecuteActivities =
                Workflow.newActivityStub(
                        ToolExecutionActivities.class,
                        ActivityOptions.newBuilder()
                                .setStartToCloseTimeout(Duration.ofSeconds(10))
                                .setRetryOptions(RetryOptions.newBuilder()
                                        .setMaximumAttempts(3)
                                        .setInitialInterval(Duration.ofMillis(10))
                                        .setBackoffCoefficient(1.0)
                                        .build())
                                .build());

        @Override
        public ApprovalState run(ApprovalRequest request) {
            this.description = request.getPlanDescription();
            Workflow.await(() -> state.phase() == WorkflowPhase.Executing || state.phase().isTerminal());
            if (state.phase() == WorkflowPhase.Executing) {
                String wfId = Workflow.getInfo().getWorkflowId();
                ToolCallResult res = sabotagedExecuteActivities.executeTool(
                        wfId,
                        request.getActionType(),
                        description,
                        state.version(),
                        state.attempts(),
                        wfId + "-v" + state.version());
                if (res.getOutcome() == ToolCallResult.Outcome.SUCCEEDED) {
                    state = spec.toolSucceeded(state).nextState();
                } else {
                    state = spec.toolFailedCleanly(state).nextState();
                }
            }
            return state;
        }

        @Override
        public void humanApprove(Reviewer reviewer, int planVersion) {
            var res = spec.humanApprove(state, reviewer, planVersion);
            if (res != null && !res.isDisabled()) {
                state = res.nextState();
            }
        }

        @Override
        public void humanReject(Reviewer reviewer, int planVersion) {
            var res = spec.humanReject(state, reviewer, planVersion);
            if (res != null && !res.isDisabled()) {
                state = res.nextState();
            }
        }

        @Override
        public void agentAmendPlan(String newDescription) {
            var res = spec.agentAmendPlan(state);
            if (res != null && !res.isDisabled()) {
                description = newDescription;
                state = res.nextState();
            }
        }

        @Override
        public void operatorAbort() {
            var res = spec.operatorAbort(state);
            if (res != null && !res.isDisabled()) {
                state = res.nextState();
            }
        }

        @Override
        public ApprovalState getState() {
            return state;
        }

        @Override
        public String getPlanDescription() {
            return description;
        }

        @Override
        public List<ObservedTransition> getObservedTrace() {
            return List.of();
        }
    }

    private static List<ObservedStep<ApprovalState>> toObservedSteps(List<ObservedTransition> raw) {
        return raw.stream()
                .map(t -> t.toObservedStep(MAPPER, ApprovalState.class, ApprovalEffect.class))
                .toList();
    }

    private static void awaitLatch(CountDownLatch latch) {
        try {
            latch.await(5, TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new RuntimeException(e);
        }
    }

    private static void sendSignalSafely(Runnable signalCall) {
        try {
            signalCall.run();
        } catch (WorkflowNotFoundException ignored) {
            // Workflow already completed before this racing signal arrived.
        }
    }
}
