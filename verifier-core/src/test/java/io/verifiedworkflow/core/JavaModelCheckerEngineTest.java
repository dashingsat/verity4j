package io.verifiedworkflow.core;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.verifiedworkflow.core.annotation.Absorbing;
import io.verifiedworkflow.core.annotation.Action;
import io.verifiedworkflow.core.annotation.Domain;
import io.verifiedworkflow.core.annotation.Goal;
import io.verifiedworkflow.core.annotation.InitialState;
import io.verifiedworkflow.core.annotation.Invariant;
import io.verifiedworkflow.core.annotation.Range;
import io.verifiedworkflow.core.annotation.VerifiedWorkflow;
import io.verifiedworkflow.core.effect.Effect;
import io.verifiedworkflow.core.effect.StepResult;
import io.verifiedworkflow.core.engine.DomainEnumerator;
import io.verifiedworkflow.core.engine.ExecutionTrace;
import io.verifiedworkflow.core.engine.JavaModelChecker;
import io.verifiedworkflow.core.engine.ObservedStep;
import io.verifiedworkflow.core.engine.TraceConformanceVerifier;
import io.verifiedworkflow.core.engine.TransitionEdge;
import io.verifiedworkflow.core.engine.VerificationOptions;
import io.verifiedworkflow.core.engine.VerificationReport;
import io.verifiedworkflow.core.engine.Violation;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import org.junit.jupiter.api.Test;

/**
 * Core positive and negative/boundary VCRM tests for REQ-CORE-001 through REQ-CORE-010.
 */
class JavaModelCheckerEngineTest {

    enum Color {
        RED,
        GREEN,
        BLUE
    }

    sealed interface TestEffect extends Effect {
        record Logged(String msg) implements TestEffect {}
    }

    // -------------------------------------------------------------------------
    // REQ-CORE-001: Immutable Record Preflight
    // -------------------------------------------------------------------------

    record NestedMetadata(String tag, int version) {}

    record CleanImmutableState(
            int step,
            Set<String> items,
            List<Integer> history,
            Map<String, String> labels,
            NestedMetadata metadata) {}

    @VerifiedWorkflow(name = "CleanImmutable")
    static class CleanImmutableSpec {
        @InitialState
        public CleanImmutableState initial() {
            return new CleanImmutableState(
                    0,
                    Set.of("a"),
                    List.of(1, 2),
                    Map.of("env", "test"),
                    new NestedMetadata("v1", 1));
        }

        @Action
        public StepResult<CleanImmutableState, TestEffect> advance(CleanImmutableState s) {
            if (s.step() >= 2) {
                return StepResult.disabled();
            }
            return StepResult.of(
                    new CleanImmutableState(
                            s.step() + 1,
                            Set.of("a", "b"),
                            List.of(1, 2, s.step() + 1),
                            Map.of("env", "test"),
                            new NestedMetadata("v2", 2)),
                    new TestEffect.Logged("step-" + (s.step() + 1)),
                    "advanced");
        }

        @Invariant
        public boolean stepWithinBounds(CleanImmutableState s) {
            return s.step() >= 0 && s.step() <= 2;
        }
    }

    @Test
    void acceptsImmutableRecordWithImmutableCollections() {
        VerificationReport<CleanImmutableState> report = JavaModelChecker.verify(new CleanImmutableSpec());

        assertThat(report.passed()).isTrue();
        assertThat(report.violations()).isEmpty();
        assertThat(report.distinctStates()).isEqualTo(3);
        assertThat(report.workflowName()).isEqualTo("CleanImmutable");
        assertThat(report.summary()).isNotBlank();
        report.assertPassed();
    }

    @VerifiedWorkflow
    static class NullInitialStateSpec {
        @InitialState
        public CleanImmutableState initial() {
            return null;
        }
    }

    static class PlainMutableClassState {
        int value = 0;
    }

    @VerifiedWorkflow
    static class NonRecordStateSpec {
        @InitialState
        public PlainMutableClassState initial() {
            return new PlainMutableClassState();
        }
    }

    record ArrayListState(List<String> mutableItems) {}

    @VerifiedWorkflow
    static class ArrayListStateSpec {
        @InitialState
        public ArrayListState initial() {
            return new ArrayListState(new ArrayList<>(List.of("x")));
        }
    }

    record HashSetState(Set<String> mutableTags) {}

    @VerifiedWorkflow
    static class HashSetStateSpec {
        @InitialState
        public HashSetState initial() {
            return new HashSetState(new HashSet<>(Set.of("x")));
        }
    }

    record HashMapState(Map<String, Integer> mutableMeta) {}

    @VerifiedWorkflow
    static class HashMapStateSpec {
        @InitialState
        public HashMapState initial() {
            return new HashMapState(new HashMap<>(Map.of("k", 1)));
        }
    }

    record TreeSetState(Set<String> sortedSet) {}

    @VerifiedWorkflow
    static class TreeSetStateSpec {
        @InitialState
        public TreeSetState initial() {
            return new TreeSetState(new TreeSet<>(Set.of("a")));
        }
    }

    record LinkedListState(List<String> linkedQueue) {}

    @VerifiedWorkflow
    static class LinkedListStateSpec {
        @InitialState
        public LinkedListState initial() {
            return new LinkedListState(new LinkedList<>(List.of("q")));
        }
    }

    @Test
    void rejectsNonRecordOrMutableState() {
        assertThatThrownBy(() -> JavaModelChecker.verify(new NullInitialStateSpec()))
                .isInstanceOf(IllegalStateException.class);

        assertThatThrownBy(() -> JavaModelChecker.verify(new NonRecordStateSpec()))
                .isInstanceOf(IllegalStateException.class);

        assertThatThrownBy(() -> JavaModelChecker.verify(new ArrayListStateSpec()))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("mutableItems");

        assertThatThrownBy(() -> JavaModelChecker.verify(new HashSetStateSpec()))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("mutableTags");

        assertThatThrownBy(() -> JavaModelChecker.verify(new HashMapStateSpec()))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("mutableMeta");

        assertThatThrownBy(() -> JavaModelChecker.verify(new TreeSetStateSpec()))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("sortedSet");

        assertThatThrownBy(() -> JavaModelChecker.verify(new LinkedListStateSpec()))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("linkedQueue");
    }

    // -------------------------------------------------------------------------
    // REQ-CORE-002: Finite Domain Enumeration
    // -------------------------------------------------------------------------

    record TupleState(String lastTuple) {}

    @VerifiedWorkflow
    static class EnumerationSpec {
        @InitialState
        public TupleState initial() {
            return new TupleState("init");
        }

        @Action
        public StepResult<TupleState, TestEffect> combine(
                TupleState s,
                Color color,
                boolean flag,
                @Range(min = 1, max = 3) int level,
                @Domain({"a", "b"}) String code) {
            if (!"init".equals(s.lastTuple())) {
                return StepResult.disabled();
            }
            return StepResult.of(new TupleState(color + ":" + flag + ":" + level + ":" + code), "combined");
        }

        @Action
        public StepResult<TupleState, TestEffect> boxedCombine(
                TupleState s,
                Boolean boxedFlag,
                @Range(min = 0, max = 1) Integer boxedNum) {
            return StepResult.disabled();
        }
    }

    @Test
    void enumeratesEnumsBooleansRangesDomains() throws NoSuchMethodException {
        Method combineMethod = EnumerationSpec.class.getMethod(
                "combine", TupleState.class, Color.class, boolean.class, int.class, String.class);

        List<List<Object>> first = DomainEnumerator.enumerate(combineMethod);
        List<List<Object>> second = DomainEnumerator.enumerate(combineMethod);

        assertThat(first).hasSize(3 * 2 * 3 * 2);
        assertThat(first).isEqualTo(second);
        assertThat(new HashSet<>(first)).hasSize(36);
        assertThat(first).contains(
                List.of(Color.RED, false, 1, "a"),
                List.of(Color.RED, false, 1, "b"),
                List.of(Color.GREEN, true, 2, "a"),
                List.of(Color.BLUE, true, 3, "b"));

        Method boxedMethod = EnumerationSpec.class.getMethod(
                "boxedCombine", TupleState.class, Boolean.class, Integer.class);
        List<List<Object>> boxedTuples = DomainEnumerator.enumerate(boxedMethod);
        assertThat(boxedTuples).containsExactlyInAnyOrder(
                List.of(false, 0),
                List.of(false, 1),
                List.of(true, 0),
                List.of(true, 1));

        VerificationReport<TupleState> report = JavaModelChecker.verify(new EnumerationSpec());
        assertThat(report.passed()).isTrue();
        // 1 initial state + 36 distinct combined states
        assertThat(report.distinctStates()).isEqualTo(37);
        assertThat(report.graph().outgoing(new TupleState("init"))).hasSize(36);
    }

    // -------------------------------------------------------------------------
    // REQ-CORE-003: Unsupported Domain Rejection
    // -------------------------------------------------------------------------

    record SimpleState(int v) {}

    @VerifiedWorkflow
    static class ZeroAndValidArgSpec {
        @InitialState
        public SimpleState initial() {
            return new SimpleState(0);
        }

        @Action
        public StepResult<SimpleState, TestEffect> zeroArg(SimpleState s) {
            if (s.v() == 0) {
                return StepResult.of(new SimpleState(1), "zero");
            }
            return StepResult.disabled();
        }

        @Action
        public StepResult<SimpleState, TestEffect> validMulti(
                SimpleState s, boolean b, @Range(min = 2, max = 3) int r) {
            if (s.v() == 1 && b) {
                return StepResult.of(new SimpleState(r), "multi");
            }
            return StepResult.disabled();
        }
    }

    @Test
    void acceptsZeroArgAndValidMultiArgActions() throws NoSuchMethodException {
        Method zeroArgMethod = ZeroAndValidArgSpec.class.getMethod("zeroArg", SimpleState.class);
        List<List<Object>> zeroTuples = DomainEnumerator.enumerate(zeroArgMethod);
        assertThat(zeroTuples).containsExactly(List.of());

        VerificationReport<SimpleState> report = JavaModelChecker.verify(new ZeroAndValidArgSpec());
        assertThat(report.passed()).isTrue();
        assertThat(report.distinctStates()).isEqualTo(4); // 0, 1, 2, 3
    }

    @VerifiedWorkflow
    static class UnannotatedStringParamSpec {
        @InitialState
        public SimpleState initial() {
            return new SimpleState(0);
        }

        @Action
        public StepResult<SimpleState, TestEffect> badStringAction(SimpleState s, String rawText) {
            return StepResult.disabled();
        }
    }

    @VerifiedWorkflow
    static class UnannotatedIntParamSpec {
        @InitialState
        public SimpleState initial() {
            return new SimpleState(0);
        }

        @Action
        public StepResult<SimpleState, TestEffect> badIntAction(SimpleState s, int rawInt) {
            return StepResult.disabled();
        }
    }

    @VerifiedWorkflow
    static class LongParamSpec {
        @InitialState
        public SimpleState initial() {
            return new SimpleState(0);
        }

        @Action
        public StepResult<SimpleState, TestEffect> badLongAction(SimpleState s, long count) {
            return StepResult.disabled();
        }
    }

    @VerifiedWorkflow
    static class DoubleParamSpec {
        @InitialState
        public SimpleState initial() {
            return new SimpleState(0);
        }

        @Action
        public StepResult<SimpleState, TestEffect> badDoubleAction(SimpleState s, double ratio) {
            return StepResult.disabled();
        }
    }

    @VerifiedWorkflow
    static class ObjectParamSpec {
        @InitialState
        public SimpleState initial() {
            return new SimpleState(0);
        }

        @Action
        public StepResult<SimpleState, TestEffect> badObjectAction(SimpleState s, Object payload) {
            return StepResult.disabled();
        }
    }

    @VerifiedWorkflow
    static class ListParamSpec {
        @InitialState
        public SimpleState initial() {
            return new SimpleState(0);
        }

        @Action
        public StepResult<SimpleState, TestEffect> badListAction(SimpleState s, List<String> items) {
            return StepResult.disabled();
        }
    }

    @Test
    void rejectsUnboundedActionParameter() {
        assertThatThrownBy(() -> JavaModelChecker.verify(new UnannotatedStringParamSpec()))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("badStringAction")
                .hasMessageMatching("(?s).*(String|rawText|arg1).*");

        assertThatThrownBy(() -> JavaModelChecker.verify(new UnannotatedIntParamSpec()))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("badIntAction")
                .hasMessageMatching("(?s).*(int|rawInt|arg1).*");

        assertThatThrownBy(() -> JavaModelChecker.verify(new LongParamSpec()))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("badLongAction")
                .hasMessageMatching("(?s).*(long|count|arg1).*");

        assertThatThrownBy(() -> JavaModelChecker.verify(new DoubleParamSpec()))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("badDoubleAction")
                .hasMessageMatching("(?s).*(double|ratio|arg1).*");

        assertThatThrownBy(() -> JavaModelChecker.verify(new ObjectParamSpec()))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("badObjectAction")
                .hasMessageMatching("(?s).*(Object|payload|arg1).*");

        assertThatThrownBy(() -> JavaModelChecker.verify(new ListParamSpec()))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("badListAction")
                .hasMessageMatching("(?s).*(List|items|arg1).*");
    }

    // -------------------------------------------------------------------------
    // REQ-CORE-004: Disabled vs. Stuttering Semantics
    // -------------------------------------------------------------------------

    @VerifiedWorkflow
    static class DisabledAndNoOpSpec {
        @InitialState
        public SimpleState initial() {
            return new SimpleState(0);
        }

        @Action
        public StepResult<SimpleState, TestEffect> explicitDisabled(SimpleState s) {
            return StepResult.disabled();
        }

        @Action
        public StepResult<SimpleState, TestEffect> nullDisabled(SimpleState s) {
            return null;
        }

        @Action
        public StepResult<SimpleState, TestEffect> duplicateNoOp(SimpleState s) {
            return StepResult.noOp(s, "dup");
        }
    }

    @Test
    void distinguishesDisabledFromNoOp() {
        VerificationReport<SimpleState> report = JavaModelChecker.verify(new DisabledAndNoOpSpec());

        assertThat(report.passed()).isTrue();
        assertThat(report.distinctStates()).isEqualTo(1);
        List<TransitionEdge<SimpleState>> edges = report.graph().outgoing(new SimpleState(0));
        assertThat(edges).hasSize(1);
        TransitionEdge<SimpleState> edge = edges.get(0);
        assertThat(edge.actionName()).isEqualTo("duplicateNoOp");
        assertThat(edge.fromId()).isEqualTo(edge.toId());
        assertThat(edge.fromState()).isEqualTo(edge.toState());
        assertThat(edge.note()).isEqualTo("dup");
    }

    // -------------------------------------------------------------------------
    // REQ-CORE-005: Exhaustive BFS & Invariant Checking
    // -------------------------------------------------------------------------

    @VerifiedWorkflow
    static class CyclicValidSpec {
        @InitialState
        public SimpleState initial() {
            return new SimpleState(0);
        }

        @Action
        public StepResult<SimpleState, TestEffect> next(SimpleState s) {
            return StepResult.of(new SimpleState((s.v() + 1) % 4), "mod4");
        }

        @Action
        public StepResult<SimpleState, TestEffect> jump(SimpleState s) {
            if (s.v() == 0) {
                return StepResult.of(new SimpleState(2), "jump2");
            }
            return StepResult.disabled();
        }

        @Invariant("alwaysNonNegativeAndSmall")
        public boolean alwaysNonNegativeAndSmall(SimpleState s) {
            return s.v() >= 0 && s.v() < 4;
        }
    }

    @Test
    void passesWhenAllInvariantsHold() {
        VerificationReport<SimpleState> report = JavaModelChecker.verify(new CyclicValidSpec());

        assertThat(report.passed()).isTrue();
        assertThat(report.violations()).isEmpty();
        assertThat(report.distinctStates()).isEqualTo(4);
        assertThat(report.maxDepth()).isGreaterThanOrEqualTo(2);
    }

    /**
     * Diamond graph:
     *   Short path (length 2): 0 -> 10 -> 99 (BAD)
     *   Long path  (length 5): 0 -> 1 -> 2 -> 3 -> 4 -> 99 (BAD)
     */
    @VerifiedWorkflow
    static class DiamondInvariantViolationSpec {
        @InitialState
        public SimpleState initial() {
            return new SimpleState(0);
        }

        @Action
        public StepResult<SimpleState, TestEffect> longStep(SimpleState s) {
            if (s.v() >= 0 && s.v() <= 3) {
                return StepResult.of(new SimpleState(s.v() + 1), "long");
            }
            if (s.v() == 4) {
                return StepResult.of(new SimpleState(99), "longToBad");
            }
            return StepResult.disabled();
        }

        @Action
        public StepResult<SimpleState, TestEffect> shortStep(SimpleState s) {
            if (s.v() == 0) {
                return StepResult.of(new SimpleState(10), "short1");
            }
            if (s.v() == 10) {
                return StepResult.of(new SimpleState(99), "short2");
            }
            return StepResult.disabled();
        }

        @Invariant("neverReach99")
        public boolean neverReach99(SimpleState s) {
            return s.v() != 99;
        }
    }

    @Test
    void catchesInvariantWithMinimalTrace() {
        VerificationReport<SimpleState> report = JavaModelChecker.verify(new DiamondInvariantViolationSpec());

        assertThat(report.passed()).isFalse();
        assertThat(report.violations()).isNotEmpty();

        Violation invViolation = report.violations().stream()
                .filter(v -> v.kind() == Violation.Kind.INVARIANT)
                .findFirst()
                .orElseThrow();

        assertThat(invViolation.propertyName()).isEqualTo("neverReach99");
        assertThat(invViolation.prefix()).isNotNull();
        assertThat(invViolation.prefix().initialState()).isEqualTo(new SimpleState(0));
        assertThat(invViolation.prefix().steps()).hasSize(2);
        assertThat(invViolation.prefix().finalState()).isEqualTo(new SimpleState(99));
        assertThat(invViolation.prefix().prettyPrint()).contains("shortStep");

        assertThatThrownBy(report::assertPassed)
                .isInstanceOf(AssertionError.class)
                .hasMessageContaining("neverReach99");
    }

    // -------------------------------------------------------------------------
    // REQ-CORE-006: State-Space Safety Cap
    // -------------------------------------------------------------------------

    @VerifiedWorkflow
    static class ThreeStateSpec {
        @InitialState
        public SimpleState initial() {
            return new SimpleState(0);
        }

        @Action
        public StepResult<SimpleState, TestEffect> inc(SimpleState s) {
            if (s.v() < 2) {
                return StepResult.of(new SimpleState(s.v() + 1), "inc");
            }
            return StepResult.disabled();
        }
    }

    @Test
    void passesAtExactMaxStatesBoundary() {
        VerificationReport<SimpleState> report = JavaModelChecker.verify(
                new ThreeStateSpec(), new VerificationOptions(3, true, true));

        assertThat(report.passed()).isTrue();
        assertThat(report.violations()).isEmpty();
        assertThat(report.distinctStates()).isEqualTo(3);
    }

    @VerifiedWorkflow
    static class UnboundedCounterSpec {
        @InitialState
        public SimpleState initial() {
            return new SimpleState(0);
        }

        @Action
        public StepResult<SimpleState, TestEffect> incForever(SimpleState s) {
            return StepResult.of(new SimpleState(s.v() + 1), "inc");
        }
    }

    @Test
    void enforcesMaxStatesCap() {
        VerificationReport<SimpleState> report = JavaModelChecker.verify(
                new UnboundedCounterSpec(), new VerificationOptions(50, true, true));

        assertThat(report.passed()).isFalse();
        assertThat(report.distinctStates()).isLessThanOrEqualTo(50);
        assertThat(report.violations())
                .anyMatch(v -> v.kind() == Violation.Kind.STATE_LIMIT);
    }

    // -------------------------------------------------------------------------
    // REQ-CORE-007: First-Class Idempotence Checking
    // -------------------------------------------------------------------------

    record SetState(Set<String> items) {}

    @VerifiedWorkflow
    static class IdempotentSetUnionSpec {
        @InitialState
        public SetState initial() {
            return new SetState(Set.of());
        }

        @Action(idempotent = true)
        public StepResult<SetState, TestEffect> addItem(SetState s, @Domain({"A", "B"}) String item) {
            if (s.items().contains(item)) {
                return StepResult.noOp(s, "already present");
            }
            HashSet<String> next = new HashSet<>(s.items());
            next.add(item);
            return StepResult.of(new SetState(Set.copyOf(next)), "added");
        }

        @Action(idempotent = true)
        public StepResult<SetState, TestEffect> alwaysDisabled(SetState s) {
            return StepResult.disabled();
        }
    }

    @Test
    void passesIdempotentAction() {
        VerificationReport<SetState> report = JavaModelChecker.verify(new IdempotentSetUnionSpec());

        assertThat(report.passed()).isTrue();
        assertThat(report.violations()).isEmpty();
        assertThat(report.distinctStates()).isEqualTo(4);
    }

    @VerifiedWorkflow
    static class NonIdempotentCounterSpec {
        @InitialState
        public SimpleState initial() {
            return new SimpleState(0);
        }

        @Action(idempotent = true)
        public StepResult<SimpleState, TestEffect> increment(SimpleState s) {
            if (s.v() >= 3) {
                return StepResult.noOp(s, "capped");
            }
            return StepResult.of(new SimpleState(s.v() + 1), "inc");
        }
    }

    @Test
    void catchesNonIdempotentAction() {
        VerificationReport<SimpleState> report = JavaModelChecker.verify(new NonIdempotentCounterSpec());

        assertThat(report.passed()).isFalse();
        Violation idempViolation = report.violations().stream()
                .filter(v -> v.kind() == Violation.Kind.IDEMPOTENCE)
                .findFirst()
                .orElseThrow();

        assertThat(idempViolation.propertyName()).contains("increment");
        assertThat(idempViolation.prefix()).isNotNull();
        int size = idempViolation.prefix().steps().size();
        assertThat(size).isGreaterThanOrEqualTo(2);
        assertThat(idempViolation.prefix().steps().get(size - 2).actionName()).isEqualTo("increment");
        assertThat(idempViolation.prefix().steps().get(size - 1).actionName()).isEqualTo("increment");

        // Disabling checkIdempotence skips the check
        VerificationReport<SimpleState> skippedReport = JavaModelChecker.verify(
                new NonIdempotentCounterSpec(), new VerificationOptions(100, false, true));
        assertThat(skippedReport.passed()).isTrue();
        assertThat(skippedReport.violations()).isEmpty();
    }

    // -------------------------------------------------------------------------
    // REQ-CORE-008: Absorbing Terminal State Checking
    // -------------------------------------------------------------------------

    record PhaseState(String phase) {}

    @VerifiedWorkflow
    static class ValidAbsorbingSpec {
        @InitialState
        public PhaseState initial() {
            return new PhaseState("OPEN");
        }

        @Action
        public StepResult<PhaseState, TestEffect> close(PhaseState s) {
            if ("OPEN".equals(s.phase())) {
                return StepResult.of(new PhaseState("CLOSED"), "closed");
            }
            return StepResult.noOp(s, "already closed");
        }

        @Action
        public StepResult<PhaseState, TestEffect> edit(PhaseState s) {
            if ("OPEN".equals(s.phase())) {
                return StepResult.noOp(s, "edited");
            }
            return StepResult.disabled();
        }

        @Absorbing("isClosed")
        public boolean isClosed(PhaseState s) {
            return "CLOSED".equals(s.phase());
        }
    }

    @Test
    void allowsNoOpAndDisabledOnAbsorbingState() {
        VerificationReport<PhaseState> report = JavaModelChecker.verify(new ValidAbsorbingSpec());

        assertThat(report.passed()).isTrue();
        assertThat(report.violations()).isEmpty();
    }

    @VerifiedWorkflow
    static class BrokenAbsorbingSpec {
        @InitialState
        public PhaseState initial() {
            return new PhaseState("OPEN");
        }

        @Action
        public StepResult<PhaseState, TestEffect> close(PhaseState s) {
            if ("OPEN".equals(s.phase())) {
                return StepResult.of(new PhaseState("CLOSED"), "closed");
            }
            return StepResult.disabled();
        }

        @Action
        public StepResult<PhaseState, TestEffect> reopen(PhaseState s) {
            if ("CLOSED".equals(s.phase())) {
                return StepResult.of(new PhaseState("OPEN"), "reopened illegally");
            }
            return StepResult.disabled();
        }

        @Absorbing("isClosed")
        public boolean isClosed(PhaseState s) {
            return "CLOSED".equals(s.phase());
        }
    }

    @Test
    void catchesMutationOfAbsorbingState() {
        VerificationReport<PhaseState> report = JavaModelChecker.verify(new BrokenAbsorbingSpec());

        assertThat(report.passed()).isFalse();
        Violation absViolation = report.violations().stream()
                .filter(v -> v.kind() == Violation.Kind.ABSORBING)
                .findFirst()
                .orElseThrow();

        assertThat(absViolation.propertyName()).contains("isClosed");
        assertThat(absViolation.prefix()).isNotNull();
        assertThat(absViolation.prefix().steps()).isNotEmpty();
        assertThat(absViolation.prefix().steps().get(absViolation.prefix().steps().size() - 1).actionName())
                .isEqualTo("reopen");
        assertThat(absViolation.prefix().finalState()).isEqualTo(new PhaseState("OPEN"));
    }

    // -------------------------------------------------------------------------
    // REQ-CORE-009: Shortest-Path Goal Synthesis
    // -------------------------------------------------------------------------

    /**
     * Length-2 path to 10: 0 --fast--> 5 --fast--> 10
     * Length-4 path to 10: 0 --slow--> 1 --slow--> 2 --slow--> 3 --slow--> 10
     * Unique path to 20:   0 --slow--> 1 --slow--> 2 --finishTwenty--> 20
     */
    @VerifiedWorkflow
    static class GoalSynthesisSpec {
        @InitialState
        public SimpleState initial() {
            return new SimpleState(0);
        }

        @Action
        public StepResult<SimpleState, TestEffect> fast(SimpleState s) {
            if (s.v() == 0) {
                return StepResult.of(new SimpleState(5), "f1");
            }
            if (s.v() == 5) {
                return StepResult.of(new SimpleState(10), "f2");
            }
            return StepResult.disabled();
        }

        @Action
        public StepResult<SimpleState, TestEffect> slow(SimpleState s) {
            if (s.v() >= 0 && s.v() <= 2) {
                return StepResult.of(new SimpleState(s.v() + 1), "s");
            }
            if (s.v() == 3) {
                return StepResult.of(new SimpleState(10), "sFinish");
            }
            return StepResult.disabled();
        }

        @Action
        public StepResult<SimpleState, TestEffect> finishTwenty(SimpleState s) {
            if (s.v() == 2) {
                return StepResult.of(new SimpleState(20), "to20");
            }
            return StepResult.disabled();
        }

        @Goal("reach_ten")
        public boolean reachTen(SimpleState s) {
            return s.v() == 10;
        }

        @Goal("reach_twenty_via_slow")
        public boolean reachTwentyViaSlow(ExecutionTrace<SimpleState> trace) {
            return trace.finalState().v() == 20 && trace.hasAction("slow");
        }
    }

    @Test
    void synthesizesShortestGoalTraces() {
        VerificationReport<SimpleState> report = JavaModelChecker.verify(new GoalSynthesisSpec());

        assertThat(report.passed()).isTrue();
        assertThat(report.goalTraces()).containsKeys("reach_ten", "reach_twenty_via_slow");

        ExecutionTrace<SimpleState> stateGoal = report.goalTraces().get("reach_ten");
        assertThat(stateGoal.initialState()).isEqualTo(new SimpleState(0));
        assertThat(stateGoal.steps()).hasSize(2);
        assertThat(stateGoal.finalState()).isEqualTo(new SimpleState(10));
        assertThat(stateGoal.hasAction("fast")).isTrue();
        assertThat(stateGoal.hasAction("slow")).isFalse();

        ExecutionTrace<SimpleState> traceGoal = report.goalTraces().get("reach_twenty_via_slow");
        assertThat(traceGoal.initialState()).isEqualTo(new SimpleState(0));
        assertThat(traceGoal.steps()).hasSize(3);
        assertThat(traceGoal.finalState()).isEqualTo(new SimpleState(20));
        assertThat(traceGoal.hasAction("slow")).isTrue();
        assertThat(traceGoal.hasAction("finishTwenty")).isTrue();
    }

    // -------------------------------------------------------------------------
    // REQ-CORE-010: In-Memory Trace Conformance Validation
    // -------------------------------------------------------------------------

    @Test
    void traceConformanceAcceptsValidAndRejectsInvalid() {
        VerificationReport<PhaseState> report = JavaModelChecker.verify(new ValidAbsorbingSpec());
        assertThat(report.passed()).isTrue();

        // Valid 0-step trace
        TraceConformanceVerifier.ConformanceResult zeroSteps = TraceConformanceVerifier.verify(
                report.graph(), new PhaseState("OPEN"), List.of());
        assertThat(zeroSteps.valid()).isTrue();
        assertThat(zeroSteps.validatedSteps()).isEqualTo(0);

        // Valid multi-step trace including noOp self-loops
        List<ObservedStep<PhaseState>> validSteps = List.of(
                ObservedStep.of("edit", new PhaseState("OPEN")),
                ObservedStep.of("close", new PhaseState("CLOSED")),
                ObservedStep.of("close", new PhaseState("CLOSED")));
        TraceConformanceVerifier.ConformanceResult validResult = TraceConformanceVerifier.verify(
                report.graph(), new PhaseState("OPEN"), validSteps);
        assertThat(validResult.valid()).isTrue();
        assertThat(validResult.validatedSteps()).isEqualTo(3);

        // Invalid transition at step index 1 (illegal transition CLOSED -> OPEN)
        List<ObservedStep<PhaseState>> invalidSteps = List.of(
                ObservedStep.of("close", new PhaseState("CLOSED")),
                ObservedStep.of("close", new PhaseState("OPEN")));
        TraceConformanceVerifier.ConformanceResult invalidResult = TraceConformanceVerifier.verify(
                report.graph(), new PhaseState("OPEN"), invalidSteps);
        assertThat(invalidResult.valid()).isFalse();
        assertThat(invalidResult.message()).contains("1");
    }
}
