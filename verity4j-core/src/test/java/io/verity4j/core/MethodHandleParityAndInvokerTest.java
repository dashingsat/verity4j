package io.verity4j.core;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.verity4j.core.annotation.Absorbing;
import io.verity4j.core.annotation.Action;
import io.verity4j.core.annotation.AlwaysEventually;
import io.verity4j.core.annotation.Eventually;
import io.verity4j.core.annotation.EventuallyAlways;
import io.verity4j.core.annotation.Fairness;
import io.verity4j.core.annotation.Goal;
import io.verity4j.core.annotation.InitialState;
import io.verity4j.core.annotation.Invariant;
import io.verity4j.core.annotation.LeadsTo;
import io.verity4j.core.annotation.Range;
import io.verity4j.core.annotation.StatePredicate;
import io.verity4j.core.annotation.StepInvariant;
import io.verity4j.core.annotation.VerifiedWorkflow;
import io.verity4j.core.effect.Effect;
import io.verity4j.core.effect.StepResult;
import io.verity4j.core.engine.ExecutionTrace;
import io.verity4j.core.engine.JavaModelChecker;
import io.verity4j.core.engine.VerificationOptions;
import io.verity4j.core.engine.VerificationReport;
import io.verity4j.core.engine.Violation;
import io.verity4j.core.internal.StateImmutabilityValidator;
import io.verity4j.core.invokerfixtures.HiddenPrivateSpecFactory;
import io.verity4j.core.property.PropertyExplorer;
import io.verity4j.core.property.PropertyOptions;
import io.verity4j.core.property.PropertyReport;
import java.io.IOException;
import java.lang.reflect.Method;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * Phase 4 verification suite for REQ-P4-001 (Hot-Path {@code MethodHandle} Invokers) and
 * REQ-P4-002 (Gradle {@code benchmark} task &amp; {@code @Tag("benchmark")} exclusion contract).
 */
class MethodHandleParityAndInvokerTest {

    private static final String TEST_CLASS_NAME = MethodHandleParityAndInvokerTest.class.getName();

    // =========================================================================
    // Stack-trace probe utility + anti-vacuous self-control
    // =========================================================================

    static final class StackProbe {
        private final Map<String, AtomicInteger> invocationCounts = new ConcurrentHashMap<>();
        private final List<String> reflectionViolations = Collections.synchronizedList(new ArrayList<>());

        void record(String label) {
            invocationCounts.computeIfAbsent(label, k -> new AtomicInteger()).incrementAndGet();
            StackTraceElement[] stack = Thread.currentThread().getStackTrace();
            for (StackTraceElement frame : stack) {
                if (frame.getClassName().equals(TEST_CLASS_NAME)) {
                    // Stop before JUnit's own reflective @Test invocation boundary
                    break;
                }
                if ("java.lang.reflect.Method".equals(frame.getClassName())
                        && "invoke".equals(frame.getMethodName())) {
                    reflectionViolations.add(label + " invoked via java.lang.reflect.Method.invoke");
                    break;
                }
            }
        }

        int count(String label) {
            AtomicInteger c = invocationCounts.get(label);
            return c == null ? 0 : c.get();
        }

        List<String> reflectionViolations() {
            return List.copyOf(reflectionViolations);
        }
    }

    static final class ReflectionProbeTarget {
        void ping(StackProbe probe) {
            probe.record("reflectionSelfControl");
        }
    }

    @Test
    void antiVacuousControl_stackProbeDetectsJavaLangReflectMethodInvoke() throws Exception {
        StackProbe probe = new StackProbe();
        Method ping = ReflectionProbeTarget.class.getDeclaredMethod("ping", StackProbe.class);
        ping.invoke(new ReflectionProbeTarget(), probe);

        assertThat(probe.count("reflectionSelfControl")).isEqualTo(1);
        assertThat(probe.reflectionViolations())
                .as("StackProbe MUST detect java.lang.reflect.Method.invoke when reflection is actually used")
                .isNotEmpty()
                .anyMatch(msg -> msg.contains("java.lang.reflect.Method.invoke"));
    }

    // =========================================================================
    // REQ-P4-001: Hot-path stack-trace probes across all annotations & engines
    // =========================================================================

    record ProbeState(int step, boolean finished) {}

    @VerifiedWorkflow(name = "FullHotPathProbeSpec")
    @LeadsTo(from = "notFinished", to = "isFinished")
    static class FullHotPathProbeSpec {
        private final StackProbe probe;

        FullHotPathProbeSpec(StackProbe probe) {
            this.probe = probe;
        }

        @InitialState
        public ProbeState initial() {
            probe.record("@InitialState");
            return new ProbeState(0, false);
        }

        @Action(name = "advance", fairness = Fairness.WEAK)
        public StepResult<ProbeState, Effect> advance(ProbeState s, @Range(min = 1, max = 2) int delta) {
            probe.record("@Action:advance");
            if (s.finished()) {
                return StepResult.disabled();
            }
            int next = Math.min(2, s.step() + delta);
            return StepResult.of(new ProbeState(next, next >= 2), "advance");
        }

        @Action(name = "finishNoOp", idempotent = true)
        public StepResult<ProbeState, Effect> finishNoOp(ProbeState s) {
            probe.record("@Action:finishNoOp");
            if (!s.finished()) {
                return StepResult.disabled();
            }
            return StepResult.noOp(s, "noop");
        }

        @Invariant("validStep")
        public boolean validStep(ProbeState s) {
            probe.record("@Invariant");
            return s.step() >= 0 && s.step() <= 2;
        }

        @StepInvariant("stepMonotonic2Arg")
        public boolean stepMonotonic2Arg(ProbeState prev, ProbeState next) {
            probe.record("@StepInvariant:2arg");
            return next.step() >= prev.step();
        }

        @StepInvariant("stepMonotonic3Arg")
        public boolean stepMonotonic3Arg(ProbeState prev, String actionName, ProbeState next) {
            probe.record("@StepInvariant:3arg");
            return actionName != null && next.step() >= prev.step();
        }

        @Absorbing("finishedAbsorbing")
        public boolean finishedAbsorbing(ProbeState s) {
            probe.record("@Absorbing");
            return s.finished();
        }

        @Eventually("reachesFinished")
        public boolean reachesFinished(ProbeState s) {
            probe.record("@Eventually");
            return s.finished();
        }

        @AlwaysEventually("alwaysEventuallyFinished")
        public boolean alwaysEventuallyFinished(ProbeState s) {
            probe.record("@AlwaysEventually");
            return s.finished();
        }

        @EventuallyAlways("eventuallyAlwaysFinished")
        public boolean eventuallyAlwaysFinished(ProbeState s) {
            probe.record("@EventuallyAlways");
            return s.finished();
        }

        @StatePredicate("notFinished")
        public boolean notFinished(ProbeState s) {
            probe.record("@StatePredicate:from");
            return !s.finished();
        }

        @StatePredicate("isFinished")
        public boolean isFinished(ProbeState s) {
            probe.record("@StatePredicate:to");
            return s.finished();
        }

        @Goal("goal_state")
        public boolean goalState(ProbeState s) {
            probe.record("@Goal:state");
            return s.finished();
        }

        @Goal("goal_trace")
        public boolean goalTrace(ExecutionTrace<ProbeState> trace) {
            probe.record("@Goal:trace");
            return trace.finalState().finished() && trace.hasAction("advance");
        }
    }

    @Test
    void javaModelCheckerHotPathUsesMethodHandlesWithoutReflectionMethodInvoke() {
        for (int workers : new int[] {1, 4}) {
            StackProbe probe = new StackProbe();
            VerificationReport<ProbeState> report = JavaModelChecker.verify(
                    new FullHotPathProbeSpec(probe),
                    VerificationOptions.defaults().withWorkers(workers));

            assertThat(report.passed()).as("workers=%d must pass", workers).isTrue();
            assertThat(report.goalTraces()).containsKeys("goal_state", "goal_trace");

            for (String expectedLabel : List.of(
                    "@InitialState",
                    "@Action:advance",
                    "@Action:finishNoOp",
                    "@Invariant",
                    "@StepInvariant:2arg",
                    "@StepInvariant:3arg",
                    "@Absorbing",
                    "@Eventually",
                    "@AlwaysEventually",
                    "@EventuallyAlways",
                    "@StatePredicate:from",
                    "@StatePredicate:to",
                    "@Goal:state",
                    "@Goal:trace")) {
                assertThat(probe.count(expectedLabel))
                        .as("Probe '%s' must actually be invoked (workers=%d)", expectedLabel, workers)
                        .isGreaterThan(0);
            }

            assertThat(probe.reflectionViolations())
                    .as("JavaModelChecker (workers=%d) must invoke all spec methods via MethodHandle, never java.lang.reflect.Method.invoke", workers)
                    .isEmpty();
        }
    }

    @Test
    void propertyExplorerHotPathUsesMethodHandlesWithoutReflectionMethodInvoke() {
        StackProbe probe = new StackProbe();
        PropertyReport<ProbeState> report = PropertyExplorer.explore(
                new FullHotPathProbeSpec(probe),
                PropertyOptions.defaults().withTrials(30).withMaxStepsPerTrial(10));

        assertThat(report.passed()).isTrue();

        for (String expectedLabel : List.of(
                "@InitialState",
                "@Action:advance",
                "@Action:finishNoOp",
                "@Invariant",
                "@StepInvariant:2arg",
                "@StepInvariant:3arg",
                "@Absorbing")) {
            assertThat(probe.count(expectedLabel))
                    .as("PropertyExplorer probe '%s' must actually be invoked", expectedLabel)
                    .isGreaterThan(0);
        }

        assertThat(probe.reflectionViolations())
                .as("PropertyExplorer must invoke all spec methods via MethodHandle, never java.lang.reflect.Method.invoke")
                .isEmpty();
    }

    private static volatile StackProbe activeAccessorProbe;

    public record AccessorProbeState(int count, String tag) {
        @Override
        public int count() {
            StackProbe p = activeAccessorProbe;
            if (p != null) {
                p.record("RecordComponent:count");
            }
            return count;
        }

        @Override
        public String tag() {
            StackProbe p = activeAccessorProbe;
            if (p != null) {
                p.record("RecordComponent:tag");
            }
            return tag;
        }
    }

    @Test
    void stateImmutabilityValidatorRecordComponentAccessorsUseMethodHandles() {
        StackProbe probe = new StackProbe();
        activeAccessorProbe = probe;
        try {
            StateImmutabilityValidator.validateStateRecord(new AccessorProbeState(42, "ok"));
        } finally {
            activeAccessorProbe = null;
        }

        assertThat(probe.count("RecordComponent:count")).isGreaterThan(0);
        assertThat(probe.count("RecordComponent:tag")).isGreaterThan(0);
        assertThat(probe.reflectionViolations())
                .as("StateImmutabilityValidator must invoke RecordComponent accessors via MethodHandle, never Method.invoke")
                .isEmpty();
    }

    // =========================================================================
    // REQ-P4-001: Exception wrapping & propagation semantics
    // =========================================================================

    static final class SampleCheckedException extends Exception {
        private static final long serialVersionUID = 1L;

        SampleCheckedException(String message) {
            super(message);
        }
    }

    static final class SampleCustomError extends Error {
        private static final long serialVersionUID = 1L;

        SampleCustomError(String message) {
            super(message);
        }
    }

    record SimpleState(int n) {}

    @VerifiedWorkflow(name = "CheckedInInitSpec")
    static class CheckedInInitSpec {
        private final SampleCheckedException ex;

        CheckedInInitSpec(SampleCheckedException ex) {
            this.ex = ex;
        }

        @InitialState
        public SimpleState initial() throws SampleCheckedException {
            throw ex;
        }
    }

    @VerifiedWorkflow(name = "CheckedInActionSpec")
    static class CheckedInActionSpec {
        private final SampleCheckedException ex;

        CheckedInActionSpec(SampleCheckedException ex) {
            this.ex = ex;
        }

        @InitialState
        public SimpleState initial() {
            return new SimpleState(0);
        }

        @Action
        public StepResult<SimpleState, Effect> boom(SimpleState s) throws SampleCheckedException {
            throw ex;
        }
    }

    @VerifiedWorkflow(name = "CheckedInEventuallySpec")
    static class CheckedInEventuallySpec {
        private final SampleCheckedException ex;

        CheckedInEventuallySpec(SampleCheckedException ex) {
            this.ex = ex;
        }

        @InitialState
        public SimpleState initial() {
            return new SimpleState(0);
        }

        @Action
        public StepResult<SimpleState, Effect> inc(SimpleState s) {
            return s.n() < 2 ? StepResult.of(new SimpleState(s.n() + 1), "inc") : StepResult.disabled();
        }

        @Eventually("checkedLiveness")
        public boolean checkedLiveness(SimpleState s) throws SampleCheckedException {
            throw ex;
        }
    }

    @VerifiedWorkflow(name = "RuntimeInInitSpec")
    static class RuntimeInInitSpec {
        private final RuntimeException ex;

        RuntimeInInitSpec(RuntimeException ex) {
            this.ex = ex;
        }

        @InitialState
        public SimpleState initial() {
            throw ex;
        }
    }

    @VerifiedWorkflow(name = "RuntimeInActionSpec")
    static class RuntimeInActionSpec {
        private final RuntimeException ex;

        RuntimeInActionSpec(RuntimeException ex) {
            this.ex = ex;
        }

        @InitialState
        public SimpleState initial() {
            return new SimpleState(0);
        }

        @Action
        public StepResult<SimpleState, Effect> boom(SimpleState s) {
            throw ex;
        }
    }

    @VerifiedWorkflow(name = "ErrorInInitSpec")
    static class ErrorInInitSpec {
        private final Error err;

        ErrorInInitSpec(Error err) {
            this.err = err;
        }

        @InitialState
        public SimpleState initial() {
            throw err;
        }
    }

    @VerifiedWorkflow(name = "ErrorInActionSpec")
    static class ErrorInActionSpec {
        private final Error err;

        ErrorInActionSpec(Error err) {
            this.err = err;
        }

        @InitialState
        public SimpleState initial() {
            return new SimpleState(0);
        }

        @Action
        public StepResult<SimpleState, Effect> boom(SimpleState s) {
            throw err;
        }
    }

    @VerifiedWorkflow(name = "RuntimeInInvariantSpec")
    static class RuntimeInInvariantSpec {
        @InitialState
        public SimpleState initial() {
            return new SimpleState(0);
        }

        @Action
        public StepResult<SimpleState, Effect> inc(SimpleState s) {
            return s.n() < 1 ? StepResult.of(new SimpleState(s.n() + 1), "inc") : StepResult.disabled();
        }

        @Invariant("explodingInv")
        public boolean explodingInv(SimpleState s) {
            if (s.n() == 1) {
                throw new IllegalArgumentException("inv-boom");
            }
            return true;
        }
    }

    @VerifiedWorkflow(name = "RuntimeInStepInvariantSpec")
    static class RuntimeInStepInvariantSpec {
        @InitialState
        public SimpleState initial() {
            return new SimpleState(0);
        }

        @Action
        public StepResult<SimpleState, Effect> inc(SimpleState s) {
            return s.n() < 1 ? StepResult.of(new SimpleState(s.n() + 1), "inc") : StepResult.disabled();
        }

        @StepInvariant("explodingStepInv")
        public boolean explodingStepInv(SimpleState prev, SimpleState next) {
            throw new IllegalArgumentException("step-inv-boom");
        }
    }

    @VerifiedWorkflow(name = "ErrorInInvariantSpec")
    static class ErrorInInvariantSpec {
        private final Error err;

        ErrorInInvariantSpec(Error err) {
            this.err = err;
        }

        @InitialState
        public SimpleState initial() {
            return new SimpleState(0);
        }

        @Invariant("errorInv")
        public boolean errorInv(SimpleState s) {
            throw err;
        }
    }

    @VerifiedWorkflow(name = "ErrorInStepInvariantSpec")
    static class ErrorInStepInvariantSpec {
        private final Error err;

        ErrorInStepInvariantSpec(Error err) {
            this.err = err;
        }

        @InitialState
        public SimpleState initial() {
            return new SimpleState(0);
        }

        @Action
        public StepResult<SimpleState, Effect> inc(SimpleState s) {
            return s.n() < 1 ? StepResult.of(new SimpleState(s.n() + 1), "inc") : StepResult.disabled();
        }

        @StepInvariant("errorStepInv")
        public boolean errorStepInv(SimpleState prev, SimpleState next) {
            throw err;
        }
    }

    @Test
    void checkedExceptionsWrapInIllegalStateExceptionPreservingExactCause() {
        SampleCheckedException initCause = new SampleCheckedException("init-checked");
        assertThatThrownBy(() -> JavaModelChecker.verify(new CheckedInInitSpec(initCause)))
                .isInstanceOf(IllegalStateException.class)
                .hasCause(initCause);
        assertThatThrownBy(() -> PropertyExplorer.explore(new CheckedInInitSpec(initCause)))
                .isInstanceOf(IllegalStateException.class)
                .hasCause(initCause);

        SampleCheckedException actionCause = new SampleCheckedException("action-checked");
        assertThatThrownBy(() -> JavaModelChecker.verify(new CheckedInActionSpec(actionCause)))
                .isInstanceOf(IllegalStateException.class)
                .hasCause(actionCause);
        assertThatThrownBy(() -> JavaModelChecker.verify(
                        new CheckedInActionSpec(actionCause),
                        VerificationOptions.defaults().withWorkers(4)))
                .isInstanceOf(IllegalStateException.class)
                .hasCause(actionCause);
        assertThatThrownBy(() -> PropertyExplorer.explore(
                        new CheckedInActionSpec(actionCause),
                        PropertyOptions.defaults().withTrials(5).withMaxStepsPerTrial(3)))
                .isInstanceOf(IllegalStateException.class)
                .hasCause(actionCause);

        SampleCheckedException livenessCause = new SampleCheckedException("eventually-checked");
        assertThatThrownBy(() -> JavaModelChecker.verify(new CheckedInEventuallySpec(livenessCause)))
                .isInstanceOf(IllegalStateException.class)
                .hasCause(livenessCause);
    }

    @Test
    void uncheckedRuntimeExceptionAndErrorPropagateUnwrapped() {
        IllegalArgumentException initRt = new IllegalArgumentException("init-rt");
        assertThatThrownBy(() -> JavaModelChecker.verify(new RuntimeInInitSpec(initRt)))
                .isSameAs(initRt);
        assertThatThrownBy(() -> PropertyExplorer.explore(new RuntimeInInitSpec(initRt)))
                .isSameAs(initRt);

        IllegalArgumentException actionRt = new IllegalArgumentException("action-rt");
        assertThatThrownBy(() -> JavaModelChecker.verify(new RuntimeInActionSpec(actionRt)))
                .isSameAs(actionRt);
        assertThatThrownBy(() -> JavaModelChecker.verify(
                        new RuntimeInActionSpec(actionRt),
                        VerificationOptions.defaults().withWorkers(4)))
                .isSameAs(actionRt);
        assertThatThrownBy(() -> PropertyExplorer.explore(
                        new RuntimeInActionSpec(actionRt),
                        PropertyOptions.defaults().withTrials(5).withMaxStepsPerTrial(3)))
                .isSameAs(actionRt);

        SampleCustomError initErr = new SampleCustomError("init-err");
        assertThatThrownBy(() -> JavaModelChecker.verify(new ErrorInInitSpec(initErr)))
                .isSameAs(initErr);
        assertThatThrownBy(() -> PropertyExplorer.explore(new ErrorInInitSpec(initErr)))
                .isSameAs(initErr);

        SampleCustomError actionErr = new SampleCustomError("action-err");
        assertThatThrownBy(() -> JavaModelChecker.verify(new ErrorInActionSpec(actionErr)))
                .isSameAs(actionErr);
        assertThatThrownBy(() -> JavaModelChecker.verify(
                        new ErrorInActionSpec(actionErr),
                        VerificationOptions.defaults().withWorkers(4)))
                .isSameAs(actionErr);
        assertThatThrownBy(() -> PropertyExplorer.explore(
                        new ErrorInActionSpec(actionErr),
                        PropertyOptions.defaults().withTrials(5).withMaxStepsPerTrial(3)))
                .isSameAs(actionErr);
    }

    @Test
    void invariantAndStepInvariantRuntimeExceptionsBecomeViolationsWhileErrorsPropagateUnwrapped() {
        VerificationReport<SimpleState> mcInvReport =
                JavaModelChecker.verify(new RuntimeInInvariantSpec());
        assertThat(mcInvReport.passed()).isFalse();
        assertThat(mcInvReport.violations())
                .anySatisfy(v -> {
                    assertThat(v.kind()).isEqualTo(Violation.Kind.INVARIANT);
                    assertThat(v.propertyName()).isEqualTo("explodingInv");
                    assertThat(v.message()).contains("inv-boom");
                });

        PropertyReport<SimpleState> propInvReport = PropertyExplorer.explore(
                new RuntimeInInvariantSpec(),
                PropertyOptions.defaults().withTrials(10).withMaxStepsPerTrial(5));
        assertThat(propInvReport.passed()).isFalse();
        assertThat(propInvReport.failure().kind()).isEqualTo(Violation.Kind.INVARIANT);
        assertThat(propInvReport.failure().propertyName()).isEqualTo("explodingInv");
        assertThat(propInvReport.failure().message()).contains("inv-boom");

        VerificationReport<SimpleState> mcStepInvReport =
                JavaModelChecker.verify(new RuntimeInStepInvariantSpec());
        assertThat(mcStepInvReport.passed()).isFalse();
        assertThat(mcStepInvReport.violations())
                .anySatisfy(v -> {
                    assertThat(v.kind()).isEqualTo(Violation.Kind.STEP_INVARIANT);
                    assertThat(v.propertyName()).isEqualTo("explodingStepInv");
                    assertThat(v.message()).contains("step-inv-boom");
                });

        PropertyReport<SimpleState> propStepInvReport = PropertyExplorer.explore(
                new RuntimeInStepInvariantSpec(),
                PropertyOptions.defaults().withTrials(10).withMaxStepsPerTrial(5));
        assertThat(propStepInvReport.passed()).isFalse();
        assertThat(propStepInvReport.failure().kind()).isEqualTo(Violation.Kind.STEP_INVARIANT);
        assertThat(propStepInvReport.failure().propertyName()).isEqualTo("explodingStepInv");
        assertThat(propStepInvReport.failure().message()).contains("step-inv-boom");

        SampleCustomError invErr = new SampleCustomError("inv-fatal-error");
        assertThatThrownBy(() -> JavaModelChecker.verify(new ErrorInInvariantSpec(invErr)))
                .isSameAs(invErr);
        assertThatThrownBy(() -> PropertyExplorer.explore(new ErrorInInvariantSpec(invErr)))
                .isSameAs(invErr);

        SampleCustomError stepInvErr = new SampleCustomError("step-inv-fatal-error");
        assertThatThrownBy(() -> JavaModelChecker.verify(new ErrorInStepInvariantSpec(stepInvErr)))
                .isSameAs(stepInvErr);
        assertThatThrownBy(() -> PropertyExplorer.explore(new ErrorInStepInvariantSpec(stepInvErr)))
                .isSameAs(stepInvErr);
    }

    // =========================================================================
    // REQ-P4-001: Cross-package private/package-private spec & parallel BFS parity
    // =========================================================================

    @Test
    void crossPackagePackagePrivateSpecWithPrivateMethodsAndPrivateRecordExecutesCleanly() {
        Object hiddenSpec = HiddenPrivateSpecFactory.create();

        VerificationReport<?> serial =
                JavaModelChecker.verify(hiddenSpec, VerificationOptions.defaults().withWorkers(1));
        VerificationReport<?> parallel =
                JavaModelChecker.verify(hiddenSpec, VerificationOptions.defaults().withWorkers(4));

        assertThat(serial.passed()).isTrue();
        assertThat(serial.distinctStates()).isEqualTo(4);
        assertThat(serial.goalTraces()).containsKeys("reached_done_state", "reached_done_trace");
        assertThat(parallel.passed()).isTrue();
        assertThat(parallel.graphFingerprint()).isEqualTo(serial.graphFingerprint());

        PropertyReport<?> propReport = PropertyExplorer.explore(
                hiddenSpec, PropertyOptions.defaults().withTrials(25).withMaxStepsPerTrial(10));
        assertThat(propReport.passed()).isTrue();
    }

    record GridState(int x, int y, boolean flag) {}

    @VerifiedWorkflow(name = "ParallelCacheGridSpec")
    static class ParallelCacheGridSpec {
        private static final int WIDTH = 15;
        private static final int HEIGHT = 15;

        @InitialState
        public GridState initial() {
            return new GridState(0, 0, false);
        }

        @Action
        public StepResult<GridState, Effect> stepX(GridState s) {
            return s.x() + 1 < WIDTH
                    ? StepResult.of(new GridState(s.x() + 1, s.y(), s.flag()), "stepX")
                    : StepResult.disabled();
        }

        @Action
        public StepResult<GridState, Effect> stepY(GridState s) {
            return s.y() + 1 < HEIGHT
                    ? StepResult.of(new GridState(s.x(), s.y() + 1, s.flag()), "stepY")
                    : StepResult.disabled();
        }

        @Action
        public StepResult<GridState, Effect> flip(GridState s) {
            return StepResult.of(new GridState(s.x(), s.y(), !s.flag()), "flip");
        }

        @Invariant("inBounds")
        public boolean inBounds(GridState s) {
            return s.x() >= 0 && s.x() < WIDTH && s.y() >= 0 && s.y() < HEIGHT;
        }

        @StepInvariant("monotonicCoords")
        public boolean monotonicCoords(GridState prev, GridState next) {
            return next.x() >= prev.x() && next.y() >= prev.y();
        }
    }

    @Test
    void parallelBfsCacheThreadSafetyProducesIdenticalFingerprintBetweenWorkers1AndWorkers4() {
        ParallelCacheGridSpec spec = new ParallelCacheGridSpec();
        VerificationReport<GridState> serial =
                JavaModelChecker.verify(spec, VerificationOptions.defaults().withWorkers(1));
        VerificationReport<GridState> parallel =
                JavaModelChecker.verify(spec, VerificationOptions.defaults().withWorkers(4));

        assertThat(serial.passed()).isTrue();
        assertThat(parallel.passed()).isTrue();
        assertThat(serial.distinctStates()).isEqualTo(450);
        assertThat(parallel.distinctStates()).isEqualTo(serial.distinctStates());
        assertThat(parallel.totalTransitions()).isEqualTo(serial.totalTransitions());
        assertThat(parallel.graphFingerprint()).isEqualTo(serial.graphFingerprint());
    }

    // =========================================================================
    // REQ-P4-002: Gradle benchmark task & @Tag("benchmark") exclusion contract
    // =========================================================================

    @Test
    void gradleConfigExcludesBenchmarkTagFromDefaultTestAndDefinesFailOnEmptyBenchmarkTask() throws IOException {
        // 1. Verify benchmark suite class itself carries @Tag("benchmark")
        Tag tag = ModelCheckerScalingBenchmarkTest.class.getAnnotation(Tag.class);
        assertThat(tag)
                .as("ModelCheckerScalingBenchmarkTest must be annotated with @Tag(\"benchmark\")")
                .isNotNull();
        assertThat(tag.value()).isEqualTo("benchmark");

        // 2. Verify build.gradle excludes 'benchmark' from default test task and defines 'benchmark' task
        Path repoRoot = findRepoRoot();
        String rootBuild = stripComments(Files.readString(repoRoot.resolve("build.gradle")));
        String coreBuild = stripComments(Files.readString(repoRoot.resolve("verity4j-core/build.gradle")));
        String combinedBuild = rootBuild + "\n" + coreBuild;

        assertThat(rootBuild)
                .as("Root build.gradle default test task must exclude @Tag(\"benchmark\")")
                .containsPattern("excludeTags\\s*\\(?\\s*['\"]benchmark['\"]\\s*\\)?");

        assertThat(combinedBuild)
                .as("Build must register a 'benchmark' Gradle task")
                .containsPattern("(tasks\\.register\\s*\\(\\s*['\"]benchmark['\"]|task\\s+benchmark\\b)");

        assertThat(combinedBuild)
                .as("Gradle 'benchmark' task must include @Tag(\"benchmark\") tests")
                .containsPattern("includeTags\\s*\\(?\\s*['\"]benchmark['\"]\\s*\\)?");

        Pattern zeroTestGuard = Pattern.compile(
                "(failOnNoDiscoveredTests|failOnNoMatchingTests|afterSuite|GradleException)");
        assertThat(zeroTestGuard.matcher(combinedBuild).find())
                .as("Gradle 'benchmark' task must explicitly fail if 0 benchmark tests execute")
                .isTrue();
    }

    private static String stripComments(String text) {
        String withoutBlock = text.replaceAll("(?s)/\\*.*?\\*/", "");
        return withoutBlock.replaceAll("(?m)//.*$", "");
    }

    private static Path findRepoRoot() {
        Path current = Path.of(System.getProperty("user.dir")).toAbsolutePath().normalize();
        while (current != null) {
            if (Files.isRegularFile(current.resolve("settings.gradle"))) {
                return current;
            }
            current = current.getParent();
        }
        throw new IllegalStateException("Could not locate repository root containing settings.gradle");
    }
}
