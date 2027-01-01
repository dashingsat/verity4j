package io.verity4j.temporal.testing;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.temporal.client.WorkflowClient;
import io.temporal.client.WorkflowOptions;
import io.temporal.client.WorkflowStub;
import io.temporal.testing.TestWorkflowEnvironment;
import io.temporal.worker.Worker;
import io.temporal.workflow.QueryMethod;
import io.temporal.workflow.SignalMethod;
import io.temporal.workflow.Workflow;
import io.temporal.workflow.WorkflowInterface;
import io.temporal.workflow.WorkflowMethod;
import io.verity4j.core.annotation.Absorbing;
import io.verity4j.core.annotation.Action;
import io.verity4j.core.annotation.Eventually;
import io.verity4j.core.annotation.Fairness;
import io.verity4j.core.annotation.Goal;
import io.verity4j.core.annotation.InitialState;
import io.verity4j.core.annotation.Invariant;
import io.verity4j.core.annotation.VerifiedWorkflow;
import io.verity4j.core.effect.Effect;
import io.verity4j.core.effect.ObservedStep;
import io.verity4j.core.effect.StepResult;
import io.verity4j.core.engine.ExecutionTrace;
import io.verity4j.core.engine.JavaModelChecker;
import io.verity4j.core.engine.TraceStep;
import io.verity4j.core.engine.VerificationReport;
import io.verity4j.temporal.ObservedTransition;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;

/**
 * Specification-derived verification tests for {@code verity4j-temporal}
 * covering REQ-TEMP-001, REQ-TEMP-002, ObservedTransition serialization,
 * and driver exception propagation / environment cleanup.
 */
class TemporalConformanceRunnerTest {

    // -------------------------------------------------------------------------
    // Isolated pure test specs & minimal Temporal workflow fixtures
    // -------------------------------------------------------------------------

    public enum Phase {
        DRAFT,
        REVIEW,
        APPROVED,
        REJECTED
    }

    public record MiniState(Phase phase, boolean reviewed) {}

    public sealed interface NoEffect extends Effect permits NoEffect.None {
        record None() implements NoEffect {}
    }

    @VerifiedWorkflow(name = "MiniApprovalWorkflow")
    public static class MiniSpec {

        @InitialState
        public MiniState initial() {
            return new MiniState(Phase.DRAFT, false);
        }

        @Action(fairness = Fairness.WEAK)
        public StepResult<MiniState, NoEffect> submit(MiniState s) {
            if (s.phase() != Phase.DRAFT) {
                return StepResult.disabled();
            }
            return StepResult.of(new MiniState(Phase.REVIEW, false), "submitted");
        }

        @Action(fairness = Fairness.WEAK)
        public StepResult<MiniState, NoEffect> approve(MiniState s) {
            if (s.phase() != Phase.REVIEW) {
                return StepResult.disabled();
            }
            return StepResult.of(new MiniState(Phase.APPROVED, true), "approved");
        }

        @Action(fairness = Fairness.WEAK)
        public StepResult<MiniState, NoEffect> reject(MiniState s) {
            if (s.phase() != Phase.REVIEW) {
                return StepResult.disabled();
            }
            return StepResult.of(new MiniState(Phase.REJECTED, false), "rejected");
        }

        @Invariant("approvedMustBeReviewed")
        public boolean approvedMustBeReviewed(MiniState s) {
            return s.phase() != Phase.APPROVED || s.reviewed();
        }

        @Absorbing("terminal")
        public boolean isTerminal(MiniState s) {
            return s.phase() == Phase.APPROVED || s.phase() == Phase.REJECTED;
        }

        @Eventually("alwaysTerminates")
        public boolean alwaysTerminates(MiniState s) {
            return isTerminal(s);
        }

        @Goal("reach_approved")
        public boolean reachApproved(MiniState s) {
            return s.phase() == Phase.APPROVED;
        }

        @Goal("reach_rejected")
        public boolean reachRejected(MiniState s) {
            return s.phase() == Phase.REJECTED;
        }
    }

    @VerifiedWorkflow(name = "FailingSpecWithGoal")
    public static class FailingSpec {

        @InitialState
        public MiniState initial() {
            return new MiniState(Phase.DRAFT, false);
        }

        @Action(fairness = Fairness.WEAK)
        public StepResult<MiniState, NoEffect> submit(MiniState s) {
            if (s.phase() != Phase.DRAFT) {
                return StepResult.disabled();
            }
            return StepResult.of(new MiniState(Phase.REVIEW, false), "submitted");
        }

        @Action(fairness = Fairness.WEAK)
        public StepResult<MiniState, NoEffect> approve(MiniState s) {
            if (s.phase() != Phase.REVIEW) {
                return StepResult.disabled();
            }
            return StepResult.of(new MiniState(Phase.APPROVED, true), "approved");
        }

        @Invariant("forbidApproved")
        public boolean forbidApproved(MiniState s) {
            return s.phase() != Phase.APPROVED;
        }

        @Goal("reach_approved")
        public boolean reachApproved(MiniState s) {
            return s.phase() == Phase.APPROVED;
        }
    }

    @VerifiedWorkflow(name = "NoGoalSpec")
    public static class NoGoalSpec {

        @InitialState
        public MiniState initial() {
            return new MiniState(Phase.DRAFT, false);
        }

        @Action(fairness = Fairness.WEAK)
        public StepResult<MiniState, NoEffect> submit(MiniState s) {
            if (s.phase() != Phase.DRAFT) {
                return StepResult.disabled();
            }
            return StepResult.of(new MiniState(Phase.APPROVED, true), "submitted");
        }

        @Absorbing("terminal")
        public boolean isTerminal(MiniState s) {
            return s.phase() == Phase.APPROVED;
        }

        @Eventually("alwaysTerminates")
        public boolean alwaysTerminates(MiniState s) {
            return isTerminal(s);
        }
    }

    public record RecordedStep(String actionName, MiniState resultingState, String note) {}

    @WorkflowInterface
    public interface MiniWorkflow {

        @WorkflowMethod
        MiniState run();

        @SignalMethod
        void submit();

        @SignalMethod
        void approve();

        @SignalMethod
        void reject();

        @QueryMethod
        List<RecordedStep> getRecordedSteps();
    }

    public static class MiniWorkflowImpl implements MiniWorkflow {

        private final MiniSpec spec = new MiniSpec();
        private MiniState state = spec.initial();
        private final List<RecordedStep> recordedSteps = new ArrayList<>();

        @Override
        public MiniState run() {
            Workflow.await(() -> spec.isTerminal(state));
            return state;
        }

        @Override
        public void submit() {
            apply("submit", spec.submit(state));
        }

        @Override
        public void approve() {
            apply("approve", spec.approve(state));
        }

        @Override
        public void reject() {
            apply("reject", spec.reject(state));
        }

        @Override
        public List<RecordedStep> getRecordedSteps() {
            return List.copyOf(recordedSteps);
        }

        private void apply(String actionName, StepResult<MiniState, NoEffect> result) {
            if (result != null && !result.isDisabled()) {
                state = result.nextState();
                recordedSteps.add(new RecordedStep(actionName, state, result.note()));
            }
        }
    }

    private static ReplayOutcome<MiniState> validOutcomeFromTrace(ExecutionTrace<MiniState> trace) {
        List<ObservedStep<MiniState>> steps = trace.steps().stream()
                .map(s -> ObservedStep.of(s.actionName(), s.args(), s.resultingState(), s.note()))
                .toList();
        return new ReplayOutcome<>(trace.initialState(), trace.finalState(), steps);
    }

    // -------------------------------------------------------------------------
    // 1. REQ-TEMP-001 (Positive): Real Temporal replay + per-goal env isolation
    // -------------------------------------------------------------------------

    @Test
    void replaysAllGoalsAndValidatesGraph() {
        VerificationReport<MiniState> report = JavaModelChecker.verify(new MiniSpec());
        assertThat(report.passed()).isTrue();
        assertThat(report.goalTraces().keySet())
                .containsExactlyInAnyOrder("reach_approved", "reach_rejected");

        Set<String> replayedGoals = new LinkedHashSet<>();
        Set<TestWorkflowEnvironment> seenEnvs =
                Collections.newSetFromMap(new IdentityHashMap<>());

        TemporalConformanceDriver<MiniState> driver = (testEnv, goalName, expectedTrace) -> {
            assertThat(testEnv).isNotNull();
            assertThat(testEnv.isShutdown()).isFalse();
            replayedGoals.add(goalName);
            seenEnvs.add(testEnv);

            String taskQueue = "mini-conformance-" + goalName;
            Worker worker = testEnv.newWorker(taskQueue);
            worker.registerWorkflowImplementationTypes(MiniWorkflowImpl.class);
            testEnv.start();

            WorkflowClient client = testEnv.getWorkflowClient();
            MiniWorkflow workflow = client.newWorkflowStub(
                    MiniWorkflow.class,
                    WorkflowOptions.newBuilder()
                            .setTaskQueue(taskQueue)
                            .setWorkflowId("goal-" + goalName)
                            .build());

            WorkflowClient.start(workflow::run);
            for (TraceStep<MiniState> step : expectedTrace.steps()) {
                switch (step.actionName()) {
                    case "submit" -> workflow.submit();
                    case "approve" -> workflow.approve();
                    case "reject" -> workflow.reject();
                    default -> throw new IllegalArgumentException(
                            "Unexpected action in trace: " + step.actionName());
                }
            }

            MiniState finalState = WorkflowStub.fromTyped(workflow).getResult(MiniState.class);
            List<ObservedStep<MiniState>> observedSteps = workflow.getRecordedSteps().stream()
                    .map(s -> ObservedStep.of(
                            s.actionName(), List.of(), s.resultingState(), s.note()))
                    .toList();

            return new ReplayOutcome<>(expectedTrace.initialState(), finalState, observedSteps);
        };

        assertThatCode(() -> TemporalConformanceRunner.replayAllGoals(report, driver))
                .doesNotThrowAnyException();

        assertThat(replayedGoals).containsExactlyInAnyOrder("reach_approved", "reach_rejected");
        assertThat(seenEnvs).hasSize(2);
        assertThat(seenEnvs).allSatisfy(env -> assertThat(env.isShutdown()).isTrue());
    }

    // -------------------------------------------------------------------------
    // 2. REQ-TEMP-001 (Negative): Final state divergence, illegal intermediate
    //    transition, and null ReplayOutcome
    // -------------------------------------------------------------------------

    @Test
    void rejectsFinalStateDivergenceAndIllegalIntermediateTransition() {
        VerificationReport<MiniState> report = JavaModelChecker.verify(new MiniSpec());
        assertThat(report.passed()).isTrue();
        ExecutionTrace<MiniState> rejectedTrace = report.goalTraces().get("reach_rejected");
        assertThat(rejectedTrace).isNotNull();

        // (a) Final state diverges from expectedTrace.finalState() even though observedSteps
        //     follow a valid path in the graph (reach_rejected path returned for reach_approved).
        TemporalConformanceDriver<MiniState> finalStateDivergenceDriver =
                (testEnv, goalName, expectedTrace) -> {
                    if ("reach_approved".equals(goalName)) {
                        return validOutcomeFromTrace(rejectedTrace);
                    }
                    return validOutcomeFromTrace(expectedTrace);
                };

        assertThatThrownBy(() -> TemporalConformanceRunner.replayAllGoals(
                        report, finalStateDivergenceDriver))
                .isInstanceOf(AssertionError.class)
                .hasMessageContaining("reach_approved");

        // (b) Final state DOES match expectedTrace.finalState(), BUT observedSteps contain
        //     an illegal intermediate transition (DRAFT -> approve -> APPROVED, skipping REVIEW).
        TemporalConformanceDriver<MiniState> illegalIntermediateDriver =
                (testEnv, goalName, expectedTrace) -> {
                    if ("reach_approved".equals(goalName)) {
                        List<ObservedStep<MiniState>> illegalSteps = List.of(
                                ObservedStep.of("approve", expectedTrace.finalState()));
                        return new ReplayOutcome<>(
                                expectedTrace.initialState(),
                                expectedTrace.finalState(),
                                illegalSteps);
                    }
                    return validOutcomeFromTrace(expectedTrace);
                };

        assertThatThrownBy(() -> TemporalConformanceRunner.replayAllGoals(
                        report, illegalIntermediateDriver))
                .isInstanceOf(AssertionError.class)
                .hasMessageContaining("TraceConformanceVerifier");

        // (c) Driver returns null ReplayOutcome.
        TemporalConformanceDriver<MiniState> nullOutcomeDriver =
                (testEnv, goalName, expectedTrace) -> {
                    if ("reach_approved".equals(goalName)) {
                        return null;
                    }
                    return validOutcomeFromTrace(expectedTrace);
                };

        assertThatThrownBy(() -> TemporalConformanceRunner.replayAllGoals(
                        report, nullOutcomeDriver))
                .isInstanceOf(AssertionError.class)
                .message()
                .isNotBlank();
    }

    // -------------------------------------------------------------------------
    // 3. REQ-TEMP-002 (Positive): Passed report with >= 1 goal executes cleanly
    // -------------------------------------------------------------------------

    @Test
    void acceptsPassedReportWithNonEmptyGoals() {
        VerificationReport<MiniState> report = JavaModelChecker.verify(new MiniSpec());
        assertThat(report.passed()).isTrue();
        assertThat(report.goalTraces()).isNotEmpty();

        AtomicInteger replayCount = new AtomicInteger();
        TemporalConformanceDriver<MiniState> driver = (testEnv, goalName, expectedTrace) -> {
            replayCount.incrementAndGet();
            return validOutcomeFromTrace(expectedTrace);
        };

        assertThatCode(() -> TemporalConformanceRunner.replayAllGoals(report, driver))
                .doesNotThrowAnyException();
        assertThat(replayCount.get()).isEqualTo(report.goalTraces().size());
    }

    // -------------------------------------------------------------------------
    // 4. REQ-TEMP-002 (Negative): Failed report, empty goals, and null args
    // -------------------------------------------------------------------------

    @Test
    void rejectsFailedReportAndEmptyGoals() {
        VerificationReport<MiniState> validReport = JavaModelChecker.verify(new MiniSpec());
        assertThat(validReport.passed()).isTrue();

        VerificationReport<MiniState> failedReport = JavaModelChecker.verify(new FailingSpec());
        assertThat(failedReport.passed()).isFalse();
        assertThat(failedReport.goalTraces()).isNotEmpty();

        VerificationReport<MiniState> emptyGoalsReport = JavaModelChecker.verify(new NoGoalSpec());
        assertThat(emptyGoalsReport.passed()).isTrue();
        assertThat(emptyGoalsReport.goalTraces()).isEmpty();

        AtomicInteger invocations = new AtomicInteger();
        TemporalConformanceDriver<MiniState> driver = (testEnv, goalName, expectedTrace) -> {
            invocations.incrementAndGet();
            return validOutcomeFromTrace(expectedTrace);
        };

        // (a) report.passed() == false -> IllegalStateException
        assertThatThrownBy(() -> TemporalConformanceRunner.replayAllGoals(failedReport, driver))
                .isInstanceOf(IllegalStateException.class);
        assertThat(invocations.get()).isZero();

        // (b) report.passed() == true with goalTraces().isEmpty() -> IllegalStateException
        assertThatThrownBy(() -> TemporalConformanceRunner.replayAllGoals(emptyGoalsReport, driver))
                .isInstanceOf(IllegalStateException.class);
        assertThat(invocations.get()).isZero();

        // (c) null report or null driver -> IllegalArgumentException or NullPointerException
        assertThatThrownBy(() -> TemporalConformanceRunner.replayAllGoals(null, driver))
                .isInstanceOfAny(IllegalArgumentException.class, NullPointerException.class);

        assertThatThrownBy(() -> TemporalConformanceRunner.replayAllGoals(validReport, null))
                .isInstanceOfAny(IllegalArgumentException.class, NullPointerException.class);
    }

    // -------------------------------------------------------------------------
    // 5. ObservedTransition serialization, round-trip & malformed JSON handling
    // -------------------------------------------------------------------------

    @Test
    void observedTransitionSerializesAndConvertsToObservedStep() throws Exception {
        ObjectMapper mapper = new ObjectMapper();
        MiniState expectedState = new MiniState(Phase.APPROVED, true);

        // Positive: from(...) -> Jackson round-trip -> toObservedStep(...)
        ObservedTransition original = ObservedTransition.from(
                "approve",
                List.of("ALICE", 1),
                expectedState,
                "quorum reached",
                mapper);

        assertThat(original.getActionName()).isEqualTo("approve");
        assertThat(original.getArgs()).containsExactly("ALICE", "1");
        assertThat(original.getStateJson()).isNotBlank();
        assertThat(original.getNote()).isEqualTo("quorum reached");

        String serialized = mapper.writeValueAsString(original);
        ObservedTransition roundTripped = mapper.readValue(serialized, ObservedTransition.class);
        assertThat(roundTripped).isEqualTo(original);

        ObservedStep<MiniState> restored = roundTripped.toObservedStep(mapper, MiniState.class);
        assertThat(restored).isEqualTo(ObservedStep.of(
                "approve",
                List.of("ALICE", "1"),
                expectedState,
                "quorum reached"));

        // Boundary: null args and null note normalize cleanly
        ObservedTransition minimal = ObservedTransition.from(
                "submit", null, new MiniState(Phase.REVIEW, false), null, mapper);
        ObservedStep<MiniState> minimalStep = minimal.toObservedStep(mapper, MiniState.class);
        assertThat(minimalStep.actionName()).isEqualTo("submit");
        assertThat(minimalStep.args()).isEmpty();
        assertThat(minimalStep.resultingState()).isEqualTo(new MiniState(Phase.REVIEW, false));
        assertThat(minimalStep.note()).isEmpty();

        // Negative: malformed, wrong-shape, and null stateJson throw IllegalArgumentException
        ObservedTransition malformed = new ObservedTransition(
                "approve", List.of(), "{not valid json", "corrupt");
        assertThatThrownBy(() -> malformed.toObservedStep(mapper, MiniState.class))
                .isInstanceOf(IllegalArgumentException.class);

        ObservedTransition wrongShape = new ObservedTransition(
                "approve", List.of(), "[1, 2, 3]", "wrong json shape");
        assertThatThrownBy(() -> wrongShape.toObservedStep(mapper, MiniState.class))
                .isInstanceOf(IllegalArgumentException.class);

        ObservedTransition nullJson = new ObservedTransition(
                "approve", List.of(), null, "missing stateJson");
        assertThatThrownBy(() -> nullJson.toObservedStep(mapper, MiniState.class))
                .isInstanceOf(IllegalArgumentException.class);
    }

    // -------------------------------------------------------------------------
    // 6. Checked exception propagation and TestWorkflowEnvironment cleanup
    // -------------------------------------------------------------------------

    @Test
    void propagatesDriverExceptionAndClosesEnvironment() {
        VerificationReport<MiniState> report = JavaModelChecker.verify(new MiniSpec());
        assertThat(report.passed()).isTrue();

        AtomicReference<TestWorkflowEnvironment> capturedEnv = new AtomicReference<>();
        AtomicReference<String> capturedGoal = new AtomicReference<>();
        TemporalConformanceDriver<MiniState> failingDriver = (testEnv, goalName, expectedTrace) -> {
            assertThat(testEnv).isNotNull();
            assertThat(testEnv.isShutdown()).isFalse();
            capturedEnv.set(testEnv);
            capturedGoal.set(goalName);
            throw new IOException("simulated Temporal driver failure");
        };

        assertThatThrownBy(() -> TemporalConformanceRunner.replayAllGoals(report, failingDriver))
                .isInstanceOfAny(AssertionError.class, RuntimeException.class)
                .hasRootCauseInstanceOf(IOException.class)
                .hasRootCauseMessage("simulated Temporal driver failure");

        assertThat(capturedGoal.get()).isIn(report.goalTraces().keySet());
        assertThat(capturedEnv.get()).isNotNull();
        assertThat(capturedEnv.get().isShutdown()).isTrue();
    }
}
