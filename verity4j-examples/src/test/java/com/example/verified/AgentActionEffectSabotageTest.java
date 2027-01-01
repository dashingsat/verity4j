package com.example.verified;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;

import com.example.verified.spec.AgentActionSpec;
import com.example.verified.spec.ApprovalEffect;
import com.example.verified.spec.ApprovalState;
import com.example.verified.spec.Reviewer;
import com.example.verified.spec.WorkflowPhase;
import com.example.verified.temporal.AgentActionWorkflow;
import com.example.verified.temporal.AgentActionWorkflowImpl;
import com.example.verified.temporal.ApprovalRequest;
import com.example.verified.temporal.SimulatedToolActivitiesImpl;
import com.example.verified.temporal.SimulatedToolActivitiesImpl.FaultMode;
import com.example.verified.temporal.SimulatedToolActivitiesImpl.TargetState;
import com.example.verified.temporal.ToolExecutionActivities;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.temporal.activity.ActivityOptions;
import io.temporal.client.WorkflowClient;
import io.temporal.client.WorkflowOptions;
import io.temporal.client.WorkflowStub;
import io.temporal.common.RetryOptions;
import io.temporal.common.WorkflowExecutionHistory;
import io.temporal.testing.TestWorkflowEnvironment;
import io.temporal.testing.WorkflowReplayer;
import io.temporal.worker.Worker;
import io.temporal.worker.WorkflowImplementationOptions;
import io.temporal.workflow.Workflow;
import io.verity4j.core.effect.Effect;
import io.verity4j.core.effect.ObservedStep;
import io.verity4j.core.effect.StepResult;
import io.verity4j.core.engine.ConformanceOptions;
import io.verity4j.core.engine.JavaModelChecker;
import io.verity4j.core.engine.StateGraph;
import io.verity4j.core.engine.TraceConformanceVerifier;
import io.verity4j.core.engine.TraceConformanceVerifier.ConformanceResult;
import io.verity4j.core.engine.VerificationReport;
import io.verity4j.temporal.ObservedTransition;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/**
 * Phase 2 RED end-to-end Temporal effect capture, dispatch-time recording, sabotage control,
 * and {@link WorkflowReplayer} determinism suite covering REQ-P2-005.
 */
class AgentActionEffectSabotageTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static StateGraph<ApprovalState> verifiedGraph;

    @BeforeAll
    static void verifyAgentActionSpec() {
        VerificationReport<ApprovalState> report = JavaModelChecker.verify(new AgentActionSpec());
        assertThat(report.passed()).isTrue();
        verifiedGraph = report.graph();
    }

    // -------------------------------------------------------------------------
    // Positive Control: Real AgentActionWorkflowImpl emits & records all 3 ApprovalEffects
    // -------------------------------------------------------------------------

    @Test
    void realWorkflowRecordsExecuteProbeAndCompensateEffectsAtDispatchTimeAndPassesConformance() {
        // Scenario 1: Approve -> Execute (timeout after apply + mid-flight abort) -> Probe -> Compensate -> RolledBack
        // Exercises ALL THREE ApprovalEffect types (ExecuteTool, ProbeToolStatus, CompensateTool)
        // AND interleaves an operatorAbort signal while ExecuteTool is in flight (verifying no transition reordering).
        String wfId1 = "pos-effects-rollback";
        String queue1 = "pos-effects-rollback-queue";
        TestWorkflowEnvironment env1 = TestWorkflowEnvironment.newInstance();
        try {
            SimulatedToolActivitiesImpl activities = new SimulatedToolActivitiesImpl();
            activities.configureFaultMode(wfId1, FaultMode.TIMEOUT_AFTER_APPLY, 0L);

            Worker worker = env1.newWorker(queue1);
            worker.registerWorkflowImplementationTypes(AgentActionWorkflowImpl.class);
            worker.registerActivitiesImplementations(activities);
            env1.start();

            AgentActionWorkflow wf = env1.getWorkflowClient().newWorkflowStub(
                    AgentActionWorkflow.class,
                    WorkflowOptions.newBuilder()
                            .setTaskQueue(queue1)
                            .setWorkflowId(wfId1)
                            .build());

            AtomicBoolean abortSent = new AtomicBoolean(false);
            activities.setBeforeExecuteHook(wfId1, () -> {
                if (abortSent.compareAndSet(false, true)) {
                    wf.operatorAbort();
                }
            });

            WorkflowClient.start(
                    wf::run,
                    new ApprovalRequest("MIGRATE_PROD", "Apply risky migration", 60L, 60L, 0L));
            wf.humanApprove(Reviewer.ALICE, 1);
            wf.humanApprove(Reviewer.BOB, 1);

            ApprovalState finalState = WorkflowStub.fromTyped(wf).getResult(ApprovalState.class);
            assertThat(finalState.phase()).isEqualTo(WorkflowPhase.RolledBack);
            assertThat(activities.getTargetRecord(wfId1).getState())
                    .isEqualTo(TargetState.RolledBack);

            List<ObservedStep<ApprovalState>> steps = toObservedStepsWithEffects(wf.getObservedTrace());
            List<Effect> allEffects = steps.stream()
                    .flatMap(s -> s.emittedEffects().stream())
                    .toList();

            long executeCount = allEffects.stream()
                    .filter(ApprovalEffect.ExecuteTool.class::isInstance)
                    .count();
            long probeCount = allEffects.stream()
                    .filter(ApprovalEffect.ProbeToolStatus.class::isInstance)
                    .count();
            long compensateCount = allEffects.stream()
                    .filter(ApprovalEffect.CompensateTool.class::isInstance)
                    .count();

            assertThat(executeCount)
                    .as("Real rollback run must record >0 ExecuteTool effects")
                    .isGreaterThan(0);
            assertThat(probeCount)
                    .as("Real rollback run must record >0 ProbeToolStatus effects")
                    .isGreaterThan(0);
            assertThat(compensateCount)
                    .as("Real rollback run must record >0 CompensateTool effects")
                    .isGreaterThan(0);

            assertThat(allEffects).containsExactly(
                    new ApprovalEffect.ExecuteTool(1, 1),
                    new ApprovalEffect.ProbeToolStatus(1),
                    new ApprovalEffect.CompensateTool(1));

            // Default verify (verifyEffects = true) MUST pass!
            ConformanceResult conformance =
                    TraceConformanceVerifier.verify(verifiedGraph, ApprovalState.initial(), steps);
            assertThat(conformance.valid())
                    .as("Real rollback trace with effects must pass default conformance: %s",
                            conformance.message())
                    .isTrue();
            assertThat(conformance.validatedSteps()).isEqualTo(steps.size());
        } finally {
            env1.close();
        }

        // Scenario 2: Retry path (TIMEOUT_BEFORE_APPLY_THEN_SUCCEED) records ExecuteTool(1,1),
        // ProbeToolStatus(1), ExecuteTool(1,2) in exact originating transition slots!
        String wfId2 = "pos-effects-retry";
        String queue2 = "pos-effects-retry-queue";
        TestWorkflowEnvironment env2 = TestWorkflowEnvironment.newInstance();
        try {
            SimulatedToolActivitiesImpl activities = new SimulatedToolActivitiesImpl();
            activities.configureFaultMode(wfId2, FaultMode.TIMEOUT_BEFORE_APPLY_THEN_SUCCEED, 0L);

            Worker worker = env2.newWorker(queue2);
            worker.registerWorkflowImplementationTypes(AgentActionWorkflowImpl.class);
            worker.registerActivitiesImplementations(activities);
            env2.start();

            AgentActionWorkflow wf = env2.getWorkflowClient().newWorkflowStub(
                    AgentActionWorkflow.class,
                    WorkflowOptions.newBuilder()
                            .setTaskQueue(queue2)
                            .setWorkflowId(wfId2)
                            .build());

            WorkflowClient.start(
                    wf::run,
                    new ApprovalRequest("DEPLOY_PATCH", "Deploy patch with retry", 60L, 60L, 0L));
            wf.humanApprove(Reviewer.ALICE, 1);
            wf.humanApprove(Reviewer.BOB, 1);

            ApprovalState finalState = WorkflowStub.fromTyped(wf).getResult(ApprovalState.class);
            assertThat(finalState.phase()).isEqualTo(WorkflowPhase.Completed);
            assertThat(finalState.attempts()).isEqualTo(2);

            List<ObservedStep<ApprovalState>> steps = toObservedStepsWithEffects(wf.getObservedTrace());
            List<Effect> allEffects = steps.stream()
                    .flatMap(s -> s.emittedEffects().stream())
                    .toList();
            assertThat(allEffects).containsExactly(
                    new ApprovalEffect.ExecuteTool(1, 1),
                    new ApprovalEffect.ProbeToolStatus(1),
                    new ApprovalEffect.ExecuteTool(1, 2));

            ConformanceResult conformance =
                    TraceConformanceVerifier.verify(verifiedGraph, ApprovalState.initial(), steps);
            assertThat(conformance.valid())
                    .as("Real retry trace with effects must pass default conformance: %s",
                            conformance.message())
                    .isTrue();
            assertThat(conformance.validatedSteps()).isEqualTo(steps.size());
        } finally {
            env2.close();
        }
    }

    // -------------------------------------------------------------------------
    // Sabotage Control 1: Dropped Effect Shell (skips dispatching/recording ExecuteTool)
    // -------------------------------------------------------------------------

    @Test
    void sabotage1_droppedEffectShellFailsDefaultsAndPassesStateOnly() {
        String wfId = "sabotage-dropped-effect";
        String queue = "sabotage-dropped-effect-queue";
        TestWorkflowEnvironment env = TestWorkflowEnvironment.newInstance();
        try {
            SimulatedToolActivitiesImpl activities = new SimulatedToolActivitiesImpl();
            activities.configureFaultMode(wfId, FaultMode.NORMAL, 0L);

            Worker worker = env.newWorker(queue);
            worker.registerWorkflowImplementationTypes(
                    failFastWorkflowOptions(), DroppedEffectWorkflowImpl.class);
            worker.registerActivitiesImplementations(activities);
            env.start();

            AgentActionWorkflow wf = env.getWorkflowClient().newWorkflowStub(
                    AgentActionWorkflow.class,
                    WorkflowOptions.newBuilder()
                            .setTaskQueue(queue)
                            .setWorkflowId(wfId)
                            .build());

            WorkflowClient.start(
                    wf::run,
                    new ApprovalRequest("DEPLOY", "Sabotage 1: drop effect", 60L, 60L, 0L));
            wf.humanApprove(Reviewer.ALICE, 1);
            wf.humanApprove(Reviewer.BOB, 1);

            ApprovalState finalState = WorkflowStub.fromTyped(wf).getResult(ApprovalState.class);
            assertThat(finalState.phase()).isEqualTo(WorkflowPhase.Completed);
            assertThat(activities.getTargetRecord(wfId).getExecuteCallCount())
                    .as("Dropped-effect shell genuinely skipped executeTool dispatch")
                    .isZero();

            List<ObservedStep<ApprovalState>> steps = toObservedStepsWithEffects(wf.getObservedTrace());
            assertThat(steps.stream().flatMap(s -> s.emittedEffects().stream()).toList()).isEmpty();

            ConformanceResult defaultsRes = TraceConformanceVerifier.verify(
                    verifiedGraph, ApprovalState.initial(), steps, ConformanceOptions.defaults());
            ConformanceResult defaultOverloadRes = TraceConformanceVerifier.verify(
                    verifiedGraph, ApprovalState.initial(), steps);
            ConformanceResult stateOnlyRes = TraceConformanceVerifier.verify(
                    verifiedGraph, ApprovalState.initial(), steps, ConformanceOptions.stateOnly());

            assertThat(defaultsRes.valid())
                    .as("Dropped ExecuteTool effect MUST fail ConformanceOptions.defaults()")
                    .isFalse();
            assertThat(defaultOverloadRes.valid()).isFalse();
            assertThat(defaultsRes.message())
                    .contains("humanApprove")
                    .contains("ExecuteTool");

            // Anti-vacuous control: state transitions themselves were 100% accurate
            assertThat(stateOnlyRes.valid())
                    .as("stateOnly() must pass because ApprovalState transitions were accurate: %s",
                            stateOnlyRes.message())
                    .isTrue();
        } finally {
            env.close();
        }
    }

    // -------------------------------------------------------------------------
    // Sabotage Control 2: Wrong Effect Payload Shell (ExecuteTool(999, 1) instead of (1, 1))
    // -------------------------------------------------------------------------

    @Test
    void sabotage2_wrongEffectPayloadShellFailsDefaultsAndPassesStateOnly() {
        String wfId = "sabotage-wrong-payload";
        String queue = "sabotage-wrong-payload-queue";
        TestWorkflowEnvironment env = TestWorkflowEnvironment.newInstance();
        try {
            SimulatedToolActivitiesImpl activities = new SimulatedToolActivitiesImpl();
            activities.configureFaultMode(wfId, FaultMode.NORMAL, 0L);

            Worker worker = env.newWorker(queue);
            worker.registerWorkflowImplementationTypes(
                    failFastWorkflowOptions(), WrongPayloadEffectWorkflowImpl.class);
            worker.registerActivitiesImplementations(activities);
            env.start();

            AgentActionWorkflow wf = env.getWorkflowClient().newWorkflowStub(
                    AgentActionWorkflow.class,
                    WorkflowOptions.newBuilder()
                            .setTaskQueue(queue)
                            .setWorkflowId(wfId)
                            .build());

            WorkflowClient.start(
                    wf::run,
                    new ApprovalRequest("DEPLOY", "Sabotage 2: wrong payload", 60L, 60L, 0L));
            wf.humanApprove(Reviewer.ALICE, 1);
            wf.humanApprove(Reviewer.BOB, 1);

            ApprovalState finalState = WorkflowStub.fromTyped(wf).getResult(ApprovalState.class);
            assertThat(finalState.phase()).isEqualTo(WorkflowPhase.Completed);

            List<ObservedStep<ApprovalState>> steps = toObservedStepsWithEffects(wf.getObservedTrace());
            assertThat(steps.stream().flatMap(s -> s.emittedEffects().stream()).toList())
                    .containsExactly(new ApprovalEffect.ExecuteTool(999, 1));

            ConformanceResult defaultsRes = TraceConformanceVerifier.verify(
                    verifiedGraph, ApprovalState.initial(), steps, ConformanceOptions.defaults());
            ConformanceResult stateOnlyRes = TraceConformanceVerifier.verify(
                    verifiedGraph, ApprovalState.initial(), steps, ConformanceOptions.stateOnly());

            assertThat(defaultsRes.valid())
                    .as("Wrong effect payload ExecuteTool(999, 1) MUST fail ConformanceOptions.defaults()")
                    .isFalse();
            assertThat(defaultsRes.message())
                    .contains("humanApprove")
                    .contains("999");

            assertThat(stateOnlyRes.valid()).isTrue();
        } finally {
            env.close();
        }
    }

    // -------------------------------------------------------------------------
    // Sabotage Control 3: Spurious Duplicate Effect Shell ([ExecuteTool(1,1), ExecuteTool(1,1)])
    // -------------------------------------------------------------------------

    @Test
    void sabotage3_spuriousDuplicateEffectShellFailsDefaultsAndPassesStateOnly() {
        String wfId = "sabotage-duplicate-effect";
        String queue = "sabotage-duplicate-effect-queue";
        TestWorkflowEnvironment env = TestWorkflowEnvironment.newInstance();
        try {
            SimulatedToolActivitiesImpl activities = new SimulatedToolActivitiesImpl();
            activities.configureFaultMode(wfId, FaultMode.NORMAL, 0L);

            Worker worker = env.newWorker(queue);
            worker.registerWorkflowImplementationTypes(
                    failFastWorkflowOptions(), DuplicateEffectWorkflowImpl.class);
            worker.registerActivitiesImplementations(activities);
            env.start();

            AgentActionWorkflow wf = env.getWorkflowClient().newWorkflowStub(
                    AgentActionWorkflow.class,
                    WorkflowOptions.newBuilder()
                            .setTaskQueue(queue)
                            .setWorkflowId(wfId)
                            .build());

            WorkflowClient.start(
                    wf::run,
                    new ApprovalRequest("DEPLOY", "Sabotage 3: duplicate effect", 60L, 60L, 0L));
            wf.humanApprove(Reviewer.ALICE, 1);
            wf.humanApprove(Reviewer.BOB, 1);

            ApprovalState finalState = WorkflowStub.fromTyped(wf).getResult(ApprovalState.class);
            assertThat(finalState.phase()).isEqualTo(WorkflowPhase.Completed);

            List<ObservedStep<ApprovalState>> steps = toObservedStepsWithEffects(wf.getObservedTrace());
            assertThat(steps.stream().flatMap(s -> s.emittedEffects().stream()).toList())
                    .containsExactly(
                            new ApprovalEffect.ExecuteTool(1, 1),
                            new ApprovalEffect.ExecuteTool(1, 1));

            ConformanceResult defaultsRes = TraceConformanceVerifier.verify(
                    verifiedGraph, ApprovalState.initial(), steps, ConformanceOptions.defaults());
            ConformanceResult stateOnlyRes = TraceConformanceVerifier.verify(
                    verifiedGraph, ApprovalState.initial(), steps, ConformanceOptions.stateOnly());

            assertThat(defaultsRes.valid())
                    .as("Spurious duplicate ExecuteTool effect MUST fail ConformanceOptions.defaults()")
                    .isFalse();
            assertThat(defaultsRes.message()).contains("humanApprove");

            assertThat(stateOnlyRes.valid()).isTrue();
        } finally {
            env.close();
        }
    }

    // -------------------------------------------------------------------------
    // Temporal WorkflowReplayer Determinism Verification for Dispatch-Time Effect Recording
    // -------------------------------------------------------------------------

    @Test
    void dispatchTimeEffectRecordingIsDeterministicUnderTemporalWorkflowReplayer() throws Exception {
        String wfId = "replay-effects-determinism";
        String queue = "replay-effects-determinism-queue";
        TestWorkflowEnvironment env = TestWorkflowEnvironment.newInstance();
        try {
            SimulatedToolActivitiesImpl activities = new SimulatedToolActivitiesImpl();
            activities.configureFaultMode(wfId, FaultMode.TIMEOUT_AFTER_APPLY, 0L);

            Worker worker = env.newWorker(queue);
            worker.registerWorkflowImplementationTypes(AgentActionWorkflowImpl.class);
            worker.registerActivitiesImplementations(activities);
            env.start();

            AgentActionWorkflow wf = env.getWorkflowClient().newWorkflowStub(
                    AgentActionWorkflow.class,
                    WorkflowOptions.newBuilder()
                            .setTaskQueue(queue)
                            .setWorkflowId(wfId)
                            .build());

            AtomicBoolean abortSent = new AtomicBoolean(false);
            activities.setBeforeExecuteHook(wfId, () -> {
                if (abortSent.compareAndSet(false, true)) {
                    wf.operatorAbort();
                }
            });

            WorkflowClient.start(
                    wf::run,
                    new ApprovalRequest("DROP_INDEX", "Drop unused prod index", 60L, 60L, 0L));
            wf.humanApprove(Reviewer.ALICE, 1);
            wf.humanApprove(Reviewer.BOB, 1);

            ApprovalState finalState = WorkflowStub.fromTyped(wf).getResult(ApprovalState.class);
            assertThat(finalState.phase()).isEqualTo(WorkflowPhase.RolledBack);

            // Confirm effects were genuinely recorded and pass conformance before replay check
            List<ObservedStep<ApprovalState>> steps = toObservedStepsWithEffects(wf.getObservedTrace());
            assertThat(steps.stream().flatMap(s -> s.emittedEffects().stream()).toList())
                    .containsExactly(
                            new ApprovalEffect.ExecuteTool(1, 1),
                            new ApprovalEffect.ProbeToolStatus(1),
                            new ApprovalEffect.CompensateTool(1));
            assertThat(TraceConformanceVerifier.verify(verifiedGraph, ApprovalState.initial(), steps).valid())
                    .isTrue();

            // Capture real workflow history JSON and replay deterministically via WorkflowReplayer
            WorkflowExecutionHistory history = env.getWorkflowClient().fetchHistory(wfId);
            assertThat(history).isNotNull();
            assertThat(history.getEvents()).isNotEmpty();

            String historyJson = history.toJson(true);
            assertThat(historyJson).isNotBlank();
            WorkflowExecutionHistory parsedHistory = WorkflowExecutionHistory.fromJson(historyJson);

            assertThatCode(() -> WorkflowReplayer.replayWorkflowExecution(
                            parsedHistory, AgentActionWorkflowImpl.class))
                    .as("Dispatch-time effect recording in AgentActionWorkflowImpl must replay deterministically")
                    .doesNotThrowAnyException();
        } finally {
            env.close();
        }
    }

    // -------------------------------------------------------------------------
    // Helper & Test-Local Sabotaged Temporal Workflow Shells
    // -------------------------------------------------------------------------

    private static WorkflowImplementationOptions failFastWorkflowOptions() {
        return WorkflowImplementationOptions.newBuilder()
                .setFailWorkflowExceptionTypes(UnsupportedOperationException.class)
                .build();
    }

    private static List<ObservedStep<ApprovalState>> toObservedStepsWithEffects(
            List<ObservedTransition> rawTrace) {
        return rawTrace.stream()
                .map(t -> t.toObservedStep(MAPPER, ApprovalState.class, ApprovalEffect.class))
                .toList();
    }

    /**
     * Sabotage 1: Runs {@link AgentActionSpec} and transitions {@link ApprovalState} accurately,
     * but skips dispatching/recording {@link ApprovalEffect.ExecuteTool}, leaving {@code emittedEffects} empty.
     */
    public static class DroppedEffectWorkflowImpl implements AgentActionWorkflow {

        private final AgentActionSpec spec = new AgentActionSpec();
        private ApprovalState state = spec.initialState();
        private String planDescription = "";
        private final List<ObservedTransition> observedTrace = new ArrayList<>();

        @Override
        public ApprovalState run(ApprovalRequest request) {
            this.planDescription = request.getPlanDescription();
            Workflow.await(() -> state.phase() == WorkflowPhase.Executing || state.phase().isTerminal());
            if (state.phase() == WorkflowPhase.Executing) {
                // Sabotage: NEVER dispatches or records ExecuteTool; jumps straight to toolSucceeded!
                StepResult<ApprovalState, ApprovalEffect> res = spec.toolSucceeded(state);
                state = res.nextState();
                observedTrace.add(ObservedTransition.from(
                        "toolSucceeded", List.of(), state, List.of(), res.note(), MAPPER));
            }
            return state;
        }

        @Override
        public void humanApprove(Reviewer reviewer, int planVersion) {
            StepResult<ApprovalState, ApprovalEffect> res = spec.humanApprove(state, reviewer, planVersion);
            if (res != null && !res.isDisabled()) {
                state = res.nextState();
                // Sabotage: always records empty effects even when spec emitted ExecuteTool(1, 1)
                observedTrace.add(ObservedTransition.from(
                        "humanApprove",
                        List.of(reviewer, planVersion),
                        state,
                        List.of(),
                        res.note(),
                        MAPPER));
            }
        }

        @Override
        public void humanReject(Reviewer reviewer, int planVersion) {
            StepResult<ApprovalState, ApprovalEffect> res = spec.humanReject(state, reviewer, planVersion);
            if (res != null && !res.isDisabled()) {
                state = res.nextState();
                observedTrace.add(ObservedTransition.from(
                        "humanReject", List.of(reviewer, planVersion), state, List.of(), res.note(), MAPPER));
            }
        }

        @Override
        public void agentAmendPlan(String newDescription) {}

        @Override
        public void operatorAbort() {}

        @Override
        public ApprovalState getState() {
            return state;
        }

        @Override
        public String getPlanDescription() {
            return planDescription;
        }

        @Override
        public List<ObservedTransition> getObservedTrace() {
            return List.copyOf(observedTrace);
        }
    }

    /**
     * Sabotage 2: Runs {@link AgentActionSpec} and executes the activity,
     * but records a corrupted payload {@code ExecuteTool(999, 1)} instead of {@code ExecuteTool(1, 1)}.
     */
    public static class WrongPayloadEffectWorkflowImpl implements AgentActionWorkflow {

        private final AgentActionSpec spec = new AgentActionSpec();
        private ApprovalState state = spec.initialState();
        private String planDescription = "";
        private final List<ObservedTransition> observedTrace = new ArrayList<>();
        private int pendingExecuteTraceIndex = -1;

        private final ToolExecutionActivities activities =
                Workflow.newActivityStub(
                        ToolExecutionActivities.class,
                        ActivityOptions.newBuilder()
                                .setStartToCloseTimeout(Duration.ofSeconds(30))
                                .setRetryOptions(RetryOptions.newBuilder().setMaximumAttempts(1).build())
                                .build());

        @Override
        public ApprovalState run(ApprovalRequest request) {
            this.planDescription = request.getPlanDescription();
            Workflow.await(() -> pendingExecuteTraceIndex >= 0 || state.phase().isTerminal());
            if (pendingExecuteTraceIndex >= 0) {
                String wfId = Workflow.getInfo().getWorkflowId();
                ObservedTransition slot = observedTrace.get(pendingExecuteTraceIndex);
                // Sabotage: record wrong version 999 instead of 1
                observedTrace.set(
                        pendingExecuteTraceIndex,
                        ObservedTransition.from(
                                slot.getActionName(),
                                slot.getArgs(),
                                state,
                                List.of(new ApprovalEffect.ExecuteTool(999, 1)),
                                slot.getNote(),
                                MAPPER));
                activities.executeTool(
                        wfId,
                        request.getActionType(),
                        planDescription,
                        state.version(),
                        state.attempts(),
                        wfId + "-v" + state.version());
                StepResult<ApprovalState, ApprovalEffect> res = spec.toolSucceeded(state);
                state = res.nextState();
                observedTrace.add(ObservedTransition.from(
                        "toolSucceeded", List.of(), state, List.of(), res.note(), MAPPER));
            }
            return state;
        }

        @Override
        public void humanApprove(Reviewer reviewer, int planVersion) {
            StepResult<ApprovalState, ApprovalEffect> res = spec.humanApprove(state, reviewer, planVersion);
            if (res != null && !res.isDisabled()) {
                state = res.nextState();
                int idx = observedTrace.size();
                observedTrace.add(ObservedTransition.from(
                        "humanApprove", List.of(reviewer, planVersion), state, List.of(), res.note(), MAPPER));
                if (res.effects() != null && !res.effects().isEmpty()) {
                    pendingExecuteTraceIndex = idx;
                }
            }
        }

        @Override
        public void humanReject(Reviewer reviewer, int planVersion) {}

        @Override
        public void agentAmendPlan(String newDescription) {}

        @Override
        public void operatorAbort() {}

        @Override
        public ApprovalState getState() {
            return state;
        }

        @Override
        public String getPlanDescription() {
            return planDescription;
        }

        @Override
        public List<ObservedTransition> getObservedTrace() {
            return List.copyOf(observedTrace);
        }
    }

    /**
     * Sabotage 3: Runs {@link AgentActionSpec} and executes the activity,
     * but records a spurious duplicate {@code ExecuteTool(1, 1)} effect on the transition.
     */
    public static class DuplicateEffectWorkflowImpl implements AgentActionWorkflow {

        private final AgentActionSpec spec = new AgentActionSpec();
        private ApprovalState state = spec.initialState();
        private String planDescription = "";
        private final List<ObservedTransition> observedTrace = new ArrayList<>();
        private int pendingExecuteTraceIndex = -1;
        private ApprovalEffect pendingEffect;

        private final ToolExecutionActivities activities =
                Workflow.newActivityStub(
                        ToolExecutionActivities.class,
                        ActivityOptions.newBuilder()
                                .setStartToCloseTimeout(Duration.ofSeconds(30))
                                .setRetryOptions(RetryOptions.newBuilder().setMaximumAttempts(1).build())
                                .build());

        @Override
        public ApprovalState run(ApprovalRequest request) {
            this.planDescription = request.getPlanDescription();
            Workflow.await(() -> pendingExecuteTraceIndex >= 0 || state.phase().isTerminal());
            if (pendingExecuteTraceIndex >= 0) {
                String wfId = Workflow.getInfo().getWorkflowId();
                ObservedTransition slot = observedTrace.get(pendingExecuteTraceIndex);
                // Sabotage: duplicate ExecuteTool effect recorded twice on the same transition
                observedTrace.set(
                        pendingExecuteTraceIndex,
                        ObservedTransition.from(
                                slot.getActionName(),
                                slot.getArgs(),
                                state,
                                List.of(pendingEffect, pendingEffect),
                                slot.getNote(),
                                MAPPER));
                activities.executeTool(
                        wfId,
                        request.getActionType(),
                        planDescription,
                        state.version(),
                        state.attempts(),
                        wfId + "-v" + state.version());
                StepResult<ApprovalState, ApprovalEffect> res = spec.toolSucceeded(state);
                state = res.nextState();
                observedTrace.add(ObservedTransition.from(
                        "toolSucceeded", List.of(), state, List.of(), res.note(), MAPPER));
            }
            return state;
        }

        @Override
        public void humanApprove(Reviewer reviewer, int planVersion) {
            StepResult<ApprovalState, ApprovalEffect> res = spec.humanApprove(state, reviewer, planVersion);
            if (res != null && !res.isDisabled()) {
                state = res.nextState();
                int idx = observedTrace.size();
                observedTrace.add(ObservedTransition.from(
                        "humanApprove", List.of(reviewer, planVersion), state, List.of(), res.note(), MAPPER));
                if (res.effects() != null && !res.effects().isEmpty()) {
                    pendingExecuteTraceIndex = idx;
                    pendingEffect = res.effects().get(0);
                }
            }
        }

        @Override
        public void humanReject(Reviewer reviewer, int planVersion) {}

        @Override
        public void agentAmendPlan(String newDescription) {}

        @Override
        public void operatorAbort() {}

        @Override
        public ApprovalState getState() {
            return state;
        }

        @Override
        public String getPlanDescription() {
            return planDescription;
        }

        @Override
        public List<ObservedTransition> getObservedTrace() {
            return List.copyOf(observedTrace);
        }
    }
}
