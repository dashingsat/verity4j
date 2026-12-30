package com.example.verified.temporal;

import com.example.verified.spec.ApprovalState;
import com.example.verified.spec.ExternalState;
import com.example.verified.spec.Reviewer;
import com.example.verified.spec.WorkflowPhase;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.temporal.client.WorkflowClient;
import io.temporal.client.WorkflowOptions;
import io.temporal.client.WorkflowStub;
import io.temporal.testing.TestWorkflowEnvironment;
import io.temporal.worker.Worker;
import io.verifiedworkflow.core.engine.ExecutionTrace;
import io.verifiedworkflow.core.engine.ObservedStep;
import io.verifiedworkflow.core.engine.TraceStep;
import io.verifiedworkflow.temporal.ObservedTransition;
import io.verifiedworkflow.temporal.ReplayOutcome;
import io.verifiedworkflow.temporal.TemporalConformanceDriver;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;

/**
 * Conformance driver replaying any JavaModelChecker-synthesized ExecutionTrace
 * against the real AgentActionWorkflow inside Temporal's TestWorkflowEnvironment.
 */
public final class AgentActionConformanceDriver implements TemporalConformanceDriver<ApprovalState> {

    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final long ESCALATION_TIMEOUT_SEC = 60L;
    private static final long EXPIRY_TIMEOUT_SEC = 60L;
    private static final long POST_TERMINAL_LINGER_SEC = 30L;
    private static final long POLL_TIMEOUT_MS = 10_000L;

    @Override
    public ReplayOutcome<ApprovalState> replay(
            TestWorkflowEnvironment testEnv,
            String goalName,
            ExecutionTrace<ApprovalState> expectedTrace) throws Exception {
        Objects.requireNonNull(testEnv, "testEnv must not be null");
        Objects.requireNonNull(goalName, "goalName must not be null");
        Objects.requireNonNull(expectedTrace, "expectedTrace must not be null");

        List<TraceStep<ApprovalState>> steps = expectedTrace.steps();
        String taskQueue = "conformance-queue-" + goalName;
        String workflowId = "conformance-" + goalName;

        SimulatedToolActivitiesImpl activities = new SimulatedToolActivitiesImpl();
        List<ToolCallResult> scriptedOutcomes = extractScriptedOutcomes(steps);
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
            TraceStep<ApprovalState> step = steps.get(i);
            ApprovalState prevState = i == 0
                    ? expectedTrace.initialState()
                    : steps.get(i - 1).resultingState();
            String action = step.actionName();

            if (prevState.phase().isTerminal()) {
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
                    if (prevState.phase().isActiveExecutionPhase()) {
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
                        "toolTimedOutAfterApply",
                        "toolTimedOutBeforeApply",
                        "probeConfirmedApplied",
                        "probeConfirmedNotApplied",
                        "compensationSucceeded" -> {
                    // Driven automatically by Temporal activities + scripted outcomes.
                }
                default -> throw new IllegalArgumentException(
                        "Unsupported action '" + action + "' in conformance trace for goal '" + goalName + "'");
            }
        }

        ApprovalState expectedFinal = expectedTrace.finalState();
        ApprovalState actualFinal;
        List<ObservedTransition> rawTrace;

        if (expectedFinal.phase().isTerminal()) {
            if (hasPostTerminalSignal) {
                int expectedStepCount = steps.size();
                awaitCondition(
                        () -> wf.getObservedTrace().size() >= expectedStepCount,
                        "post-terminal signal was not observed in trace for goal '" + goalName + "'");
            }
            actualFinal = WorkflowStub.fromTyped(wf).getResult(ApprovalState.class);
            rawTrace = wf.getObservedTrace();
        } else {
            int expectedStepCount = steps.size();
            awaitCondition(
                    () -> wf.getObservedTrace().size() >= expectedStepCount
                            && expectedFinal.equals(wf.getState()),
                    "non-terminal goal '" + goalName + "' did not reach expected state " + expectedFinal);
            actualFinal = wf.getState();
            rawTrace = wf.getObservedTrace();
        }

        SimulatedToolActivitiesImpl.TargetRecord record = activities.getTargetRecord(workflowId);
        if (record.getState() != expectedFinal.externalState()) {
            throw new AssertionError(
                    "TargetRecord externalState mismatch for goal '" + goalName
                            + "': expected " + expectedFinal.externalState()
                            + " but got " + record.getState());
        }
        int expectedAppliedVersion = expectedFinal.externalState() == ExternalState.NotApplied
                ? 0
                : expectedFinal.executedVersion();
        if (record.getAppliedVersion() != expectedAppliedVersion) {
            throw new AssertionError(
                    "TargetRecord appliedVersion mismatch for goal '" + goalName
                            + "': expected " + expectedAppliedVersion
                            + " but got " + record.getAppliedVersion());
        }

        List<ObservedStep<ApprovalState>> observedSteps = rawTrace.stream()
                .map(t -> t.toObservedStep(MAPPER, ApprovalState.class))
                .toList();

        return new ReplayOutcome<>(ApprovalState.initial(), actualFinal, observedSteps);
    }

    private static List<ToolCallResult> extractScriptedOutcomes(List<TraceStep<ApprovalState>> steps) {
        List<ToolCallResult> outcomes = new ArrayList<>();
        for (TraceStep<ApprovalState> step : steps) {
            switch (step.actionName()) {
                case "toolSucceeded" ->
                        outcomes.add(new ToolCallResult(ToolCallResult.Outcome.SUCCEEDED, true));
                case "toolFailedCleanly" ->
                        outcomes.add(new ToolCallResult(ToolCallResult.Outcome.FAILED_CLEANLY, false));
                case "toolTimedOutAfterApply" ->
                        outcomes.add(new ToolCallResult(ToolCallResult.Outcome.TIMED_OUT_AMBIGUOUSLY, true));
                case "toolTimedOutBeforeApply" ->
                        outcomes.add(new ToolCallResult(ToolCallResult.Outcome.TIMED_OUT_AMBIGUOUSLY, false));
                default -> {
                    // Not a tool execution outcome step.
                }
            }
        }
        return outcomes;
    }

    private static boolean hasMidFlightAbort(ExecutionTrace<ApprovalState> trace) {
        List<TraceStep<ApprovalState>> steps = trace.steps();
        for (int i = 0; i < steps.size(); i++) {
            if ("operatorAbort".equals(steps.get(i).actionName())) {
                ApprovalState prev = i == 0 ? trace.initialState() : steps.get(i - 1).resultingState();
                if (prev.phase().isActiveExecutionPhase()) {
                    return true;
                }
            }
        }
        return false;
    }

    private static boolean hasPostTerminalSignal(List<TraceStep<ApprovalState>> steps) {
        for (int i = 0; i < steps.size() - 1; i++) {
            if (steps.get(i).resultingState().phase().isTerminal()) {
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
