package com.example.verified;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.example.verified.spec.AgentActionSpec;
import com.example.verified.spec.AgentActionSystemSpec;
import com.example.verified.spec.ApprovalEffect;
import com.example.verified.testspecs.AgentActionSpecBuggy;
import com.example.verified.spec.ApprovalState;
import com.example.verified.spec.Reviewer;
import com.example.verified.spec.WorkflowPhase;
import com.example.verified.spec.WorldState;
import com.example.verified.temporal.AgentActionConformanceDriver;
import com.example.verified.temporal.AgentActionWorkflow;
import com.example.verified.temporal.AgentActionWorkflowImpl;
import com.example.verified.temporal.ApprovalRequest;
import com.example.verified.temporal.SimulatedToolActivitiesImpl;
import com.example.verified.temporal.SimulatedToolActivitiesImpl.FaultMode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.temporal.client.WorkflowClient;
import io.temporal.client.WorkflowNotFoundException;
import io.temporal.client.WorkflowOptions;
import io.temporal.client.WorkflowStub;
import io.temporal.testing.TestWorkflowEnvironment;
import io.temporal.worker.Worker;
import io.verity4j.core.effect.ObservedStep;
import io.verity4j.core.engine.JavaModelChecker;
import io.verity4j.core.engine.TraceConformanceVerifier;
import io.verity4j.core.engine.VerificationOptions;
import io.verity4j.core.engine.VerificationReport;
import io.verity4j.temporal.ObservedTransition;
import io.verity4j.temporal.testing.TemporalConformanceDriver;
import io.verity4j.temporal.testing.TemporalConformanceRunner;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.jupiter.api.Test;

/**
 * Temporal conformance, fuzz, and negative trace-validation tests for
 * {@link AgentActionWorkflowImpl} covering REQ-TEMP-001, REQ-TEMP-002, and REQ-EX-008.
 */
class AgentActionTemporalConformanceTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    @Test
    void replaysAll11GoalsInTemporal() {
        VerificationReport<WorldState> report = JavaModelChecker.verify(new AgentActionSystemSpec());
        assertThat(report.passed()).isTrue();
        assertThat(report.distinctStates()).isEqualTo(170);
        assertThat(report.goalTraces()).hasSize(11);

        assertThatCode(() -> TemporalConformanceRunner.replayAllGoals(
                        report, new AgentActionConformanceDriver()))
                .doesNotThrowAnyException();
    }

    @Test
    void conformanceRunnerRejectsFailedReport() {
        // Negative control 1: Buggy V1 spec fails verification -> runner must reject with IllegalStateException
        VerificationReport<AgentActionSpecBuggy.BuggyState> buggyReport =
                JavaModelChecker.verify(new AgentActionSpecBuggy());
        assertThat(buggyReport.passed()).isFalse();

        AtomicBoolean driverInvoked = new AtomicBoolean(false);
        TemporalConformanceDriver<AgentActionSpecBuggy.BuggyState> guardDriver =
                (testEnv, goalName, expectedTrace) -> {
                    driverInvoked.set(true);
                    throw new AssertionError("Driver must never be invoked for a failed report");
                };

        assertThatThrownBy(() -> TemporalConformanceRunner.replayAllGoals(buggyReport, guardDriver))
                .isInstanceOf(IllegalStateException.class);
        assertThat(driverInvoked.get()).isFalse();

        // Negative control 2: Failed WorldState report passed directly with AgentActionConformanceDriver
        VerificationReport<WorldState> cappedReport = JavaModelChecker.verify(
                new AgentActionSystemSpec(), new VerificationOptions(5, true, true));
        assertThat(cappedReport.passed()).isFalse();

        assertThatThrownBy(() -> TemporalConformanceRunner.replayAllGoals(
                        cappedReport, new AgentActionConformanceDriver()))
                .isInstanceOf(IllegalStateException.class);
    }

    @Test
    void validatesTenSeededTemporalFuzzRuns() {
        AgentActionSpec spec = new AgentActionSpec();
        AgentActionSystemSpec sysSpec = new AgentActionSystemSpec();
        VerificationReport<ApprovalState> report = JavaModelChecker.verify(spec);
        assertThat(report.passed()).isTrue();
        assertThat(report.distinctStates()).isEqualTo(146);

        FaultMode[] faultModes = FaultMode.values();
        assertThat(faultModes).hasSize(5);

        for (int seed = 0; seed < 10; seed++) {
            Random rng = new Random(42L + seed);
            FaultMode faultMode = faultModes[seed % faultModes.length];
            boolean injectMidFlightAbort = rng.nextBoolean();
            String workflowId = "fuzz-agent-approval-seed-" + seed;
            String taskQueue = "fuzz-queue-seed-" + seed;

            TestWorkflowEnvironment testEnv = TestWorkflowEnvironment.newInstance();
            try {
                SimulatedToolActivitiesImpl activities = new SimulatedToolActivitiesImpl();
                activities.configureFaultMode(workflowId, faultMode, 0L);

                Worker worker = testEnv.newWorker(taskQueue);
                worker.registerWorkflowImplementationTypes(AgentActionWorkflowImpl.class);
                worker.registerActivitiesImplementations(activities);
                testEnv.start();

                WorkflowClient client = testEnv.getWorkflowClient();
                AgentActionWorkflow wf = client.newWorkflowStub(
                        AgentActionWorkflow.class,
                        WorkflowOptions.newBuilder()
                                .setTaskQueue(taskQueue)
                                .setWorkflowId(workflowId)
                                .build());

                AtomicBoolean abortHookFired = new AtomicBoolean(false);
                if (injectMidFlightAbort) {
                    activities.setBeforeExecuteHook(workflowId, () -> {
                        if (abortHookFired.compareAndSet(false, true)) {
                            sendSignalSafely(wf::operatorAbort);
                        }
                    });
                }

                ApprovalRequest request = new ApprovalRequest(
                        "DEPLOY_PROD_PATCH",
                        "Initial plan v1 for fuzz seed " + seed,
                        60L,
                        60L,
                        0L);
                WorkflowClient.start(wf::run, request);

                int plannedSteps = 3 + rng.nextInt(5);
                for (int step = 0; step < plannedSteps; step++) {
                    ApprovalState current = wf.getState();
                    if (current.phase().isTerminal()) {
                        break;
                    }

                    int roll = rng.nextInt(100);
                    if (roll < 30) {
                        // Valid eligible approval on current version
                        Reviewer reviewer = pickEligibleReviewer(current.phase(), rng);
                        sendSignalSafely(() -> wf.humanApprove(reviewer, current.version()));
                    } else if (roll < 45) {
                        // Duplicate approval click
                        if (!current.approvals().isEmpty()) {
                            Reviewer existing = current.approvals().iterator().next();
                            sendSignalSafely(() -> wf.humanApprove(existing, current.version()));
                        } else {
                            Reviewer reviewer = rng.nextBoolean() ? Reviewer.ALICE : Reviewer.BOB;
                            sendSignalSafely(() -> wf.humanApprove(reviewer, current.version()));
                            sendSignalSafely(() -> wf.humanApprove(reviewer, current.version()));
                        }
                    } else if (roll < 60) {
                        // Agent plan amendment + optional stale v1 click
                        final int currentSeed = seed;
                        final int currentStep = step;
                        sendSignalSafely(() -> wf.agentAmendPlan(
                                "Amended plan v2 seed=" + currentSeed + " step=" + currentStep));
                        if (rng.nextBoolean()) {
                            Reviewer staleReviewer = rng.nextBoolean() ? Reviewer.ALICE : Reviewer.BOB;
                            sendSignalSafely(() -> wf.humanApprove(staleReviewer, 1));
                        }
                    } else if (roll < 70) {
                        // Stale v1 click or ineligible reviewer click
                        Reviewer r = Reviewer.values()[rng.nextInt(Reviewer.values().length)];
                        int version = rng.nextBoolean() ? 1 : current.version();
                        sendSignalSafely(() -> wf.humanApprove(r, version));
                    } else if (roll < 85) {
                        // Advance virtual clock past escalation / expiry timer
                        testEnv.sleep(Duration.ofSeconds(65));
                    } else if (roll < 93) {
                        // Review-phase or in-flight operator abort
                        sendSignalSafely(wf::operatorAbort);
                    } else {
                        // Human rejection
                        Reviewer rejector = pickEligibleReviewer(current.phase(), rng);
                        sendSignalSafely(() -> wf.humanReject(rejector, current.version()));
                    }
                }

                // Wait for workflow completion (auto time-skipping resolves any remaining SLA timers)
                ApprovalState finalState = WorkflowStub.fromTyped(wf).getResult(ApprovalState.class);

                assertThat(finalState.phase().isTerminal())
                        .as("seed %d (fault=%s) must reach a terminal phase, got %s", seed, faultMode, finalState)
                        .isTrue();

                SimulatedToolActivitiesImpl.TargetRecord target = activities.getTargetRecord(workflowId);
                assertThat(target).as("seed %d target record", seed).isNotNull();
                WorldState finalWorld = new WorldState(
                        finalState,
                        AgentActionConformanceDriver.toExternalState(target.getState()),
                        target.getAppliedVersion());

                assertThat(spec.attemptsWithinBudget(finalState)).isTrue();
                assertThat(sysSpec.noExecutionWithoutCurrentQuorum(finalWorld)).isTrue();
                assertThat(sysSpec.noDoubleExecution(finalWorld)).isTrue();
                assertThat(sysSpec.externalConsistencyAndConvergence(finalWorld))
                        .as("seed %d WorldState consistency failed: %s", seed, finalWorld)
                        .isTrue();
                assertThat(sysSpec.abortRespected(finalWorld)).isTrue();

                List<ObservedTransition> rawTrace = wf.getObservedTrace();
                assertThat(rawTrace)
                        .as("seed %d observed trace must be non-empty", seed)
                        .isNotEmpty();

                List<ObservedStep<ApprovalState>> observedSteps = rawTrace.stream()
                        .map(t -> t.toObservedStep(MAPPER, ApprovalState.class, ApprovalEffect.class))
                        .toList();

                assertThat(observedSteps.get(observedSteps.size() - 1).resultingState())
                        .as("seed %d last observed step must match finalState", seed)
                        .isEqualTo(finalState);

                TraceConformanceVerifier.ConformanceResult conformance =
                        TraceConformanceVerifier.verify(
                                report.graph(), ApprovalState.initial(), observedSteps);
                assertThat(conformance.valid())
                        .as("seed %d (fault=%s) trace conformance failed: %s",
                                seed, faultMode, conformance.message())
                        .isTrue();
                assertThat(conformance.validatedSteps()).isEqualTo(observedSteps.size());
            } finally {
                testEnv.close();
            }
        }
    }

    @Test
    void rejectsMutatedTemporalTrace() {
        VerificationReport<ApprovalState> report = JavaModelChecker.verify(new AgentActionSpec());
        assertThat(report.passed()).isTrue();

        String workflowId = "mutated-trace-check";
        String taskQueue = "mutated-trace-queue";
        TestWorkflowEnvironment testEnv = TestWorkflowEnvironment.newInstance();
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
                    new ApprovalRequest("ROTATE_KEYS", "Rotate prod keys", 60L, 60L, 0L));
            wf.humanApprove(Reviewer.ALICE, 1);
            wf.humanApprove(Reviewer.BOB, 1);

            ApprovalState finalState = WorkflowStub.fromTyped(wf).getResult(ApprovalState.class);
            assertThat(finalState.phase()).isEqualTo(WorkflowPhase.Completed);

            List<ObservedStep<ApprovalState>> validSteps = wf.getObservedTrace().stream()
                    .map(t -> t.toObservedStep(MAPPER, ApprovalState.class, ApprovalEffect.class))
                    .toList();
            assertThat(validSteps).hasSizeGreaterThanOrEqualTo(3);

            // Baseline positive control: unmutated real trace passes
            TraceConformanceVerifier.ConformanceResult validResult =
                    TraceConformanceVerifier.verify(report.graph(), ApprovalState.initial(), validSteps);
            assertThat(validResult.valid()).isTrue();

            // Mutate the final step's state to an inconsistent Completed/executedVersion=0 state
            List<ObservedStep<ApprovalState>> mutatedSteps = new ArrayList<>(validSteps);
            int lastIdx = mutatedSteps.size() - 1;
            ObservedStep<ApprovalState> lastStep = mutatedSteps.get(lastIdx);
            ApprovalState originalFinal = lastStep.resultingState();
            ApprovalState corruptedFinal = new ApprovalState(
                    originalFinal.phase(),
                    originalFinal.version(),
                    originalFinal.approvals(),
                    originalFinal.abortRequested(),
                    0,
                    originalFinal.attempts());
            mutatedSteps.set(
                    lastIdx,
                    ObservedStep.of(
                            lastStep.actionName(),
                            lastStep.args(),
                            corruptedFinal,
                            lastStep.note()));

            TraceConformanceVerifier.ConformanceResult mutatedResult =
                    TraceConformanceVerifier.verify(report.graph(), ApprovalState.initial(), mutatedSteps);
            assertThat(mutatedResult.valid()).isFalse();
            assertThat(mutatedResult.validatedSteps()).isEqualTo(lastIdx);
            assertThat(mutatedResult.message()).contains("Step " + lastIdx);
        } finally {
            testEnv.close();
        }
    }

    private static Reviewer pickEligibleReviewer(WorkflowPhase phase, Random rng) {
        if (phase == WorkflowPhase.Escalated) {
            Reviewer[] all = Reviewer.values();
            return all[rng.nextInt(all.length)];
        }
        return rng.nextBoolean() ? Reviewer.ALICE : Reviewer.BOB;
    }

    private static void sendSignalSafely(Runnable signalCall) {
        try {
            signalCall.run();
        } catch (WorkflowNotFoundException ignored) {
            // Workflow already reached a terminal state and closed before the signal arrived.
        }
    }
}
