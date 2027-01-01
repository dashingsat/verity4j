package com.example.verified.temporal;

import com.example.verified.spec.AgentActionSpec;
import com.example.verified.spec.ApprovalEffect;
import com.example.verified.spec.ApprovalState;
import com.example.verified.spec.ExternalState;
import com.example.verified.spec.Reviewer;
import com.example.verified.spec.WorkflowPhase;
import com.example.verified.spec.WorldState;
import com.example.verified.temporal.SimulatedToolActivitiesImpl.ScriptedOutcome;
import com.example.verified.temporal.SimulatedToolActivitiesImpl.TargetSnapshot;
import com.example.verified.temporal.SimulatedToolActivitiesImpl.TargetState;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.temporal.client.WorkflowClient;
import io.temporal.client.WorkflowOptions;
import io.temporal.client.WorkflowStub;
import io.temporal.testing.TestWorkflowEnvironment;
import io.temporal.worker.Worker;
import io.verity4j.core.effect.ObservedStep;
import io.verity4j.core.engine.ExecutionTrace;
import io.verity4j.core.engine.JavaModelChecker;
import io.verity4j.core.engine.StateGraph;
import io.verity4j.core.engine.TraceConformanceVerifier;
import io.verity4j.core.engine.TraceStep;
import io.verity4j.temporal.ObservedTransition;
import io.verity4j.temporal.testing.ReplayOutcome;
import io.verity4j.temporal.testing.TemporalConformanceDriver;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;

/**
 * Conformance driver replaying {@code AgentActionSystemSpec} closed-world {@code @Goal} traces
 * against the real {@link AgentActionWorkflow} inside Temporal's {@link TestWorkflowEnvironment}.
 *
 * <p>Validates:
 * <ol>
 *   <li>Live workflow {@code ObservedStep<ApprovalState>} trace against pure {@link AgentActionSpec}.</li>
 *   <li>Closed-world {@code ObservedStep<WorldState>} trace reconstructed from real post-activity
 *       ground-truth snapshots (never copied from {@code expectedTrace}).</li>
 *   <li>Strict single-probe execution: {@code probeCallCount} equals the exact number of
 *       {@code toolTimedOut} transitions in the observed trace.</li>
 * </ol>
 */
public final class AgentActionConformanceDriver implements TemporalConformanceDriver<WorldState> {

    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final StateGraph<ApprovalState> WORKFLOW_GRAPH =
            JavaModelChecker.<ApprovalState>verify(new AgentActionSpec()).graph();

    private static final long ESCALATION_TIMEOUT_SEC = 60L;
    private static final long EXPIRY_TIMEOUT_SEC = 60L;
    private static final long POST_TERMINAL_LINGER_SEC = 30L;
    private static final long POLL_TIMEOUT_MS = 10_000L;

    @Override
    public ReplayOutcome<WorldState> replay(
            TestWorkflowEnvironment testEnv,
            String goalName,
            ExecutionTrace<WorldState> expectedTrace) throws Exception {
        Objects.requireNonNull(testEnv, "testEnv must not be null");
        Objects.requireNonNull(goalName, "goalName must not be null");
        Objects.requireNonNull(expectedTrace, "expectedTrace must not be null");

        List<TraceStep<WorldState>> steps = expectedTrace.steps();
        String taskQueue = "conformance-queue-" + goalName;
        String workflowId = "conformance-" + goalName;

        SimulatedToolActivitiesImpl activities = new SimulatedToolActivitiesImpl();
        List<ScriptedOutcome> scriptedOutcomes = extractScriptedOutcomes(steps);
        if (!scriptedOutcomes.isEmpty()) {
            activities.scriptOutcomes(workflowId, scriptedOutcomes);
        }

        boolean hasMidFlightAbort = hasMidFlightAbort(expectedTrace);
        boolean hasPostTerminalSignal = hasPostTerminalSignal(steps);
        long lingerSeconds = hasPostTerminalSignal ? POST_TERMINAL_LINGER_SEC : 0L;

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

        CountDownLatch abortSentLatch = new CountDownLatch(1);
        if (hasMidFlightAbort) {
            activities.setBeforeExecuteHook(workflowId, () -> {
                wf.operatorAbort();
                abortSentLatch.countDown();
            });
        }

        ApprovalRequest request = new ApprovalRequest(
                "CONFORMANCE_ACTION",
                "Conformance replay plan for goal: " + goalName,
                ESCALATION_TIMEOUT_SEC,
                EXPIRY_TIMEOUT_SEC,
                lingerSeconds);
        WorkflowClient.start(wf::run, request);

        for (int i = 0; i < steps.size(); i++) {
            TraceStep<WorldState> step = steps.get(i);
            WorldState prevState = i == 0
                    ? expectedTrace.initialState()
                    : steps.get(i - 1).resultingState();
            String action = step.actionName();

            if (prevState.workflow().phase().isTerminal()) {
                awaitCondition(
                        () -> wf.getState().phase().isTerminal(),
                        "workflow did not reach terminal state before post-terminal signal at step " + i);
            }

            switch (action) {
                case "humanApprove" -> {
                    Reviewer reviewer = (Reviewer) step.args().get(0);
                    int planVersion = ((Number) step.args().get(1)).intValue();
                    wf.humanApprove(reviewer, planVersion);
                }
                case "humanReject" -> {
                    Reviewer reviewer = (Reviewer) step.args().get(0);
                    int planVersion = ((Number) step.args().get(1)).intValue();
                    wf.humanReject(reviewer, planVersion);
                }
                case "agentAmendPlan" ->
                        wf.agentAmendPlan("Amended plan for " + goalName + " at step " + i);
                case "operatorAbort" -> {
                    if (prevState.workflow().phase().isActiveExecutionPhase()) {
                        if (!abortSentLatch.await(10, TimeUnit.SECONDS)) {
                            throw new AssertionError(
                                    "Timed out waiting for mid-flight operatorAbort hook on goal '"
                                            + goalName + "'");
                        }
                    } else {
                        wf.operatorAbort();
                    }
                }
                case "escalationTimerFired" -> {
                    int expectedPriorSteps = i;
                    awaitCondition(
                            () -> wf.getObservedTrace().size() >= expectedPriorSteps
                                    && wf.getState().phase() == WorkflowPhase.PendingReview,
                            "workflow not ready in PendingReview before escalationTimerFired at step " + i);
                    testEnv.sleep(Duration.ofSeconds(ESCALATION_TIMEOUT_SEC + 5));
                    awaitCondition(
                            () -> wf.getState().phase() == WorkflowPhase.Escalated,
                            "workflow did not transition to Escalated after escalation timer at step " + i);
                }
                case "expiryTimerFired" -> {
                    int expectedPriorSteps = i;
                    awaitCondition(
                            () -> wf.getObservedTrace().size() >= expectedPriorSteps
                                    && wf.getState().phase() == WorkflowPhase.Escalated,
                            "workflow not ready in Escalated before expiryTimerFired at step " + i);
                    testEnv.sleep(Duration.ofSeconds(EXPIRY_TIMEOUT_SEC + 5));
                    awaitCondition(
                            () -> wf.getState().phase() == WorkflowPhase.Expired,
                            "workflow did not transition to Expired after expiry timer at step " + i);
                }
                case "toolSucceeded",
                        "toolFailedCleanly",
                        "toolTimedOut",
                        "probeConfirmedApplied",
                        "probeConfirmedNotApplied",
                        "compensationSucceeded" -> {
                    // Driven automatically by Temporal activities + scripted outcomes.
                }
                default -> throw new IllegalArgumentException(
                        "Unsupported action '" + action + "' in conformance trace for goal '" + goalName + "'");
            }
        }

        WorldState expectedFinal = expectedTrace.finalState();
        ApprovalState actualApprovalFinal;
        List<ObservedTransition> rawTrace;

        if (expectedFinal.workflow().phase().isTerminal()) {
            if (hasPostTerminalSignal) {
                int expectedStepCount = steps.size();
                awaitCondition(
                        () -> wf.getObservedTrace().size() >= expectedStepCount,
                        "post-terminal signal was not observed in trace for goal '" + goalName + "'");
            }
            actualApprovalFinal = WorkflowStub.fromTyped(wf).getResult(ApprovalState.class);
            rawTrace = wf.getObservedTrace();
        } else {
            int expectedStepCount = steps.size();
            awaitCondition(
                    () -> wf.getObservedTrace().size() >= expectedStepCount
                            && expectedFinal.workflow().equals(wf.getState()),
                    "non-terminal goal '" + goalName + "' did not reach expected state "
                            + expectedFinal.workflow());
            actualApprovalFinal = wf.getState();
            rawTrace = wf.getObservedTrace();
        }

        // 1. Validate raw workflow trace directly against pure AgentActionSpec StateGraph<ApprovalState>
        List<ObservedStep<ApprovalState>> workflowSteps = rawTrace.stream()
                .map(t -> t.toObservedStep(MAPPER, ApprovalState.class, ApprovalEffect.class))
                .toList();
        TraceConformanceVerifier.ConformanceResult workflowConformance =
                TraceConformanceVerifier.verify(WORKFLOW_GRAPH, ApprovalState.initial(), workflowSteps);
        if (!workflowConformance.valid()) {
            throw new AssertionError(
                    "Pure AgentActionSpec StateGraph rejected workflow trace for goal '"
                            + goalName + "': " + workflowConformance.message());
        }

        // 2. Verify ground-truth TargetRecord matches expected closed-world final state
        SimulatedToolActivitiesImpl.TargetRecord record = activities.getTargetRecord(workflowId);
        ExternalState actualRemoteState = toExternalState(record.getState());
        if (actualRemoteState != expectedFinal.remoteState()) {
            throw new AssertionError(
                    "TargetRecord externalState mismatch for goal '" + goalName
                            + "': expected " + expectedFinal.remoteState()
                            + " but got " + actualRemoteState);
        }
        if (record.getAppliedVersion() != expectedFinal.remoteAppliedVersion()) {
            throw new AssertionError(
                    "TargetRecord appliedVersion mismatch for goal '" + goalName
                            + "': expected " + expectedFinal.remoteAppliedVersion()
                            + " but got " + record.getAppliedVersion());
        }

        // 3. Enforce strict single-probe invariant: probeCallCount == count("toolTimedOut")
        long timeoutCount = workflowSteps.stream()
                .filter(s -> "toolTimedOut".equals(s.actionName()))
                .count();
        if (record.getProbeCallCount() != timeoutCount) {
            throw new AssertionError(
                    "Single-probe violation for goal '" + goalName
                            + "': expected probeCallCount=" + timeoutCount
                            + " (matching toolTimedOut count) but observed " + record.getProbeCallCount());
        }

        // 4. Reconstruct ObservedStep<WorldState> from real post-activity ground-truth snapshots
        List<TargetSnapshot> snapshots = activities.getObservedSnapshots(workflowId);
        List<ObservedStep<WorldState>> worldSteps = reconstructWorldSteps(workflowSteps, snapshots);

        WorldState actualWorldFinal = new WorldState(
                actualApprovalFinal, actualRemoteState, record.getAppliedVersion());
        return new ReplayOutcome<>(WorldState.initial(), actualWorldFinal, worldSteps);
    }

    public static ExternalState toExternalState(TargetState state) {
        return switch (state) {
            case NotApplied -> ExternalState.NotApplied;
            case Applied -> ExternalState.Applied;
            case RolledBack -> ExternalState.RolledBack;
        };
    }

    private static List<ObservedStep<WorldState>> reconstructWorldSteps(
            List<ObservedStep<ApprovalState>> workflowSteps,
            List<TargetSnapshot> snapshots) {
        List<ObservedStep<WorldState>> worldSteps = new ArrayList<>(workflowSteps.size());
        TargetSnapshot currentRemote = new TargetSnapshot(TargetState.NotApplied, 0);
        int snapshotCursor = 0;

        for (ObservedStep<ApprovalState> wfStep : workflowSteps) {
            String action = wfStep.actionName();
            if ("toolSucceeded".equals(action)
                    || "toolFailedCleanly".equals(action)
                    || "toolTimedOut".equals(action)
                    || "compensationSucceeded".equals(action)) {
                if (snapshotCursor >= snapshots.size()) {
                    throw new AssertionError(
                            "Missing ground-truth TargetSnapshot for activity-driven action '" + action + "'");
                }
                currentRemote = snapshots.get(snapshotCursor++);
            }
            WorldState worldState = new WorldState(
                    wfStep.resultingState(),
                    toExternalState(currentRemote.state()),
                    currentRemote.appliedVersion());
            worldSteps.add(ObservedStep.of(
                    action, wfStep.args(), worldState, wfStep.emittedEffects(), wfStep.note()));
        }
        return List.copyOf(worldSteps);
    }

    private static List<ScriptedOutcome> extractScriptedOutcomes(List<TraceStep<WorldState>> steps) {
        List<ScriptedOutcome> outcomes = new ArrayList<>();
        for (TraceStep<WorldState> step : steps) {
            switch (step.actionName()) {
                case "toolSucceeded" ->
                        outcomes.add(new ScriptedOutcome(ToolCallResult.Outcome.SUCCEEDED, true));
                case "toolFailedCleanly" ->
                        outcomes.add(new ScriptedOutcome(ToolCallResult.Outcome.FAILED_CLEANLY, false));
                case "toolTimedOut" -> {
                    boolean applied = !step.args().isEmpty() && Boolean.TRUE.equals(step.args().get(0));
                    outcomes.add(new ScriptedOutcome(ToolCallResult.Outcome.TIMED_OUT_AMBIGUOUSLY, applied));
                }
                default -> {
                    // Not a tool execution outcome step.
                }
            }
        }
        return outcomes;
    }

    private static boolean hasMidFlightAbort(ExecutionTrace<WorldState> trace) {
        List<TraceStep<WorldState>> steps = trace.steps();
        for (int i = 0; i < steps.size(); i++) {
            if ("operatorAbort".equals(steps.get(i).actionName())) {
                WorldState prev = i == 0 ? trace.initialState() : steps.get(i - 1).resultingState();
                if (prev.workflow().phase().isActiveExecutionPhase()) {
                    return true;
                }
            }
        }
        return false;
    }

    private static boolean hasPostTerminalSignal(List<TraceStep<WorldState>> steps) {
        for (int i = 0; i < steps.size() - 1; i++) {
            if (steps.get(i).resultingState().workflow().phase().isTerminal()) {
                return true;
            }
        }
        return false;
    }

    private static void awaitCondition(BooleanSupplier condition, String failureMessage)
            throws InterruptedException {
        long deadlineNanos = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(POLL_TIMEOUT_MS);
        while (System.nanoTime() < deadlineNanos) {
            if (condition.getAsBoolean()) {
                return;
            }
            Thread.sleep(10);
        }
        if (!condition.getAsBoolean()) {
            throw new AssertionError("Timed out: " + failureMessage);
        }
    }
}
