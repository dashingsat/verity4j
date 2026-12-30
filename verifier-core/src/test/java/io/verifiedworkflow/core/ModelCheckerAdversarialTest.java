package io.verifiedworkflow.core;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.verifiedworkflow.core.annotation.Action;
import io.verifiedworkflow.core.annotation.Domain;
import io.verifiedworkflow.core.annotation.Eventually;
import io.verifiedworkflow.core.annotation.Goal;
import io.verifiedworkflow.core.annotation.InitialState;
import io.verifiedworkflow.core.annotation.Invariant;
import io.verifiedworkflow.core.annotation.LeadsTo;
import io.verifiedworkflow.core.annotation.Range;
import io.verifiedworkflow.core.annotation.StatePredicate;
import io.verifiedworkflow.core.annotation.VerifiedWorkflow;
import io.verifiedworkflow.core.effect.Effect;
import io.verifiedworkflow.core.effect.StepResult;
import io.verifiedworkflow.core.engine.DomainEnumerator;
import io.verifiedworkflow.core.engine.ExecutionTrace;
import io.verifiedworkflow.core.engine.JavaModelChecker;
import io.verifiedworkflow.core.engine.ObservedStep;
import io.verifiedworkflow.core.engine.TraceConformanceVerifier;
import io.verifiedworkflow.core.engine.TraceStep;
import io.verifiedworkflow.core.engine.TransitionEdge;
import io.verifiedworkflow.core.engine.VerificationOptions;
import io.verifiedworkflow.core.engine.VerificationReport;
import io.verifiedworkflow.core.engine.Violation;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/**
 * Adversarial & corner-case test suite covering ADV-CORE-01 through ADV-CORE-08
 * and negative/boundary VCRM controls for REQ-CORE-001..010.
 */
class ModelCheckerAdversarialTest {

    sealed interface AdvEffect extends Effect {
        record Ping(String label) implements AdvEffect {}
    }

    record SimpleState(int v) {}

    // -------------------------------------------------------------------------
    // ADV-CORE-01 & ADV-CORE-02: Nested Mutable Collections & Record Array Trap
    // -------------------------------------------------------------------------

    record OuterNestedListState(List<List<String>> nested) {}

    @VerifiedWorkflow
    static class NestedMutableListSpec {
        @InitialState
        public OuterNestedListState initial() {
            return new OuterNestedListState(List.of(new ArrayList<>(List.of("sneaky"))));
        }
    }

    record InnerMapRecord(Map<String, Integer> m) {}

    record OuterNestedRecordState(InnerMapRecord sub) {}

    @VerifiedWorkflow
    static class NestedMutableRecordSpec {
        @InitialState
        public OuterNestedRecordState initial() {
            return new OuterNestedRecordState(new InnerMapRecord(new HashMap<>(Map.of("k", 1))));
        }
    }

    record StringArrayState(String[] tags) {}

    @VerifiedWorkflow
    static class StringArrayStateSpec {
        @InitialState
        public StringArrayState initial() {
            return new StringArrayState(new String[] {"a", "b"});
        }
    }

    record PrimitiveArrayState(int[] counts) {}

    @VerifiedWorkflow
    static class PrimitiveArrayStateSpec {
        @InitialState
        public PrimitiveArrayState initial() {
            return new PrimitiveArrayState(new int[] {1, 2});
        }
    }

    @Test
    void rejectsNestedMutableCollectionsAndArrays() {
        // ADV-CORE-01a: List.of(new ArrayList<>())
        assertThatThrownBy(() -> JavaModelChecker.verify(new NestedMutableListSpec()))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("nested");

        // ADV-CORE-01b: nested sub-record with HashMap
        assertThatThrownBy(() -> JavaModelChecker.verify(new NestedMutableRecordSpec()))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageMatching("(?s).*(sub\\.m|m).*");

        // ADV-CORE-02a: String[] array component
        assertThatThrownBy(() -> JavaModelChecker.verify(new StringArrayStateSpec()))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("tags");

        // ADV-CORE-02b: primitive array component
        assertThatThrownBy(() -> JavaModelChecker.verify(new PrimitiveArrayStateSpec()))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("counts");
    }

    // -------------------------------------------------------------------------
    // ADV-CORE-03: null Return vs StepResult.disabled() vs Null nextState
    // -------------------------------------------------------------------------

    @VerifiedWorkflow
    static class NullAndDisabledOnlySpec {
        @InitialState
        public SimpleState initial() {
            return new SimpleState(0);
        }

        @Action
        public StepResult<SimpleState, AdvEffect> a1Null(SimpleState s) {
            return null;
        }

        @Action
        public StepResult<SimpleState, AdvEffect> a2Disabled(SimpleState s) {
            return StepResult.disabled();
        }
    }

    @VerifiedWorkflow
    static class EnabledNullNextStateSpec {
        @InitialState
        public SimpleState initial() {
            return new SimpleState(0);
        }

        @Action
        public StepResult<SimpleState, AdvEffect> a3NullNext(SimpleState s) {
            return new StepResult<>(null, List.of(), "bad", false);
        }
    }

    @VerifiedWorkflow
    static class ExplicitOfSameStateSpec {
        @InitialState
        public SimpleState initial() {
            return new SimpleState(0);
        }

        @Action(fair = true)
        public StepResult<SimpleState, AdvEffect> sameStateViaOf(SimpleState s) {
            return StepResult.of(new SimpleState(0), new AdvEffect.Ping("same"), "same");
        }

        @Eventually("reachOne")
        public boolean reachOne(SimpleState s) {
            return s.v() == 1;
        }
    }

    @Test
    void handlesNullNextStateAndExplicitSameStateOf() {
        // a1 (null) and a2 (disabled) emit 0 edges cleanly
        VerificationReport<SimpleState> disabledReport = JavaModelChecker.verify(new NullAndDisabledOnlySpec());
        assertThat(disabledReport.passed()).isTrue();
        assertThat(disabledReport.graph().outgoing(new SimpleState(0))).isEmpty();

        // a3 (enabled with null nextState) aborts cleanly with IllegalStateException (never raw NPE)
        assertThatThrownBy(() -> JavaModelChecker.verify(new EnabledNullNextStateSpec()))
                .isInstanceOf(IllegalStateException.class);

        // StepResult.of(s, effect, "same") returning equal state is stuttering (fromId == toId), not progress
        VerificationReport<SimpleState> sameReport = JavaModelChecker.verify(new ExplicitOfSameStateSpec());
        List<TransitionEdge<SimpleState>> edges = sameReport.graph().outgoing(new SimpleState(0));
        assertThat(edges).hasSize(1);
        assertThat(edges.get(0).fromId()).isEqualTo(edges.get(0).toId());
        assertThat(sameReport.passed()).isFalse();
        assertThat(sameReport.violations()).anyMatch(v -> v.kind() == Violation.Kind.DEADLOCK);
    }

    // -------------------------------------------------------------------------
    // ADV-CORE-04: Degenerate @Range & Empty @Domain
    // -------------------------------------------------------------------------

    @VerifiedWorkflow
    static class InvertedRangeSpec {
        @InitialState
        public SimpleState initial() {
            return new SimpleState(0);
        }

        @Action
        public StepResult<SimpleState, AdvEffect> invertedRangeAction(
                SimpleState s, @Range(min = 5, max = 2) int x) {
            return StepResult.disabled();
        }
    }

    @VerifiedWorkflow
    static class EmptyDomainSpec {
        @InitialState
        public SimpleState initial() {
            return new SimpleState(0);
        }

        @Action
        public StepResult<SimpleState, AdvEffect> emptyDomainAction(
                SimpleState s, @Domain({}) String code) {
            return StepResult.disabled();
        }
    }

    @VerifiedWorkflow
    static class SingleElementRangeSpec {
        @InitialState
        public SimpleState initial() {
            return new SimpleState(0);
        }

        @Action
        public StepResult<SimpleState, AdvEffect> exactRangeAction(
                SimpleState s, @Range(min = 3, max = 3) int x) {
            if (s.v() == 0) {
                return StepResult.of(new SimpleState(x), "set3");
            }
            return StepResult.disabled();
        }
    }

    @Test
    void rejectsInvalidRangeAndEmptyDomain() throws NoSuchMethodException {
        // Fixture A: inverted @Range(min=5, max=2)
        assertThatThrownBy(() -> JavaModelChecker.verify(new InvertedRangeSpec()))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("invertedRangeAction")
                .hasMessageMatching("(?s).*(int|x|arg1|Range).*");

        // Fixture B: empty @Domain({})
        assertThatThrownBy(() -> JavaModelChecker.verify(new EmptyDomainSpec()))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("emptyDomainAction")
                .hasMessageMatching("(?s).*(String|code|arg1|Domain).*");

        // Fixture C: single-element @Range(min=3, max=3) succeeds with cardinality 1
        Method m = SingleElementRangeSpec.class.getMethod("exactRangeAction", SimpleState.class, int.class);
        assertThat(DomainEnumerator.enumerate(m)).containsExactly(List.of(3));

        VerificationReport<SimpleState> report = JavaModelChecker.verify(new SingleElementRangeSpec());
        assertThat(report.passed()).isTrue();
        assertThat(report.distinctStates()).isEqualTo(2);
        assertThat(report.graph().containsState(new SimpleState(3))).isTrue();
    }

    // -------------------------------------------------------------------------
    // ADV-CORE-05 & REQ-CORE-009: Duplicate Names, Dangling @LeadsTo, Bad @Goal
    // -------------------------------------------------------------------------

    @VerifiedWorkflow
    static class DuplicateGoalSpec {
        @InitialState
        public SimpleState initial() {
            return new SimpleState(0);
        }

        @Goal("same")
        public boolean goalA(SimpleState s) {
            return s.v() == 0;
        }

        @Goal("same")
        public boolean goalB(SimpleState s) {
            return s.v() == 0;
        }
    }

    @VerifiedWorkflow
    static class DuplicateStatePredicateSpec {
        @InitialState
        public SimpleState initial() {
            return new SimpleState(0);
        }

        @StatePredicate("dup")
        public boolean predA(SimpleState s) {
            return s.v() == 0;
        }

        @StatePredicate("dup")
        public boolean predB(SimpleState s) {
            return s.v() == 1;
        }
    }

    @VerifiedWorkflow
    @LeadsTo(from = "ok", to = "nonExistent")
    static class DanglingLeadsToSpec {
        @InitialState
        public SimpleState initial() {
            return new SimpleState(0);
        }

        @StatePredicate("ok")
        public boolean ok(SimpleState s) {
            return s.v() == 0;
        }
    }

    @VerifiedWorkflow
    static class BadGoalSignatureStringSpec {
        @InitialState
        public SimpleState initial() {
            return new SimpleState(0);
        }

        @Goal("badString")
        public boolean badGoal(String wrongType) {
            return true;
        }
    }

    @VerifiedWorkflow
    static class BadGoalSignatureTwoArgsSpec {
        @InitialState
        public SimpleState initial() {
            return new SimpleState(0);
        }

        @Goal("badTwoArgs")
        public boolean badGoal(SimpleState s, int extra) {
            return true;
        }
    }

    @VerifiedWorkflow
    static class UnreachableGoalSpec {
        @InitialState
        public SimpleState initial() {
            return new SimpleState(0);
        }

        @Action
        public StepResult<SimpleState, AdvEffect> stepToOne(SimpleState s) {
            return s.v() == 0 ? StepResult.of(new SimpleState(1), "to1") : StepResult.disabled();
        }

        @Goal("reachable")
        public boolean reachable(SimpleState s) {
            return s.v() == 1;
        }

        @Goal("unreachable")
        public boolean unreachable(SimpleState s) {
            return s.v() == 999;
        }
    }

    @Test
    void rejectsDuplicateGoalNamesAndBadSignatures() {
        assertThatThrownBy(() -> JavaModelChecker.verify(new DuplicateGoalSpec()))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("same");

        assertThatThrownBy(() -> JavaModelChecker.verify(new DuplicateStatePredicateSpec()))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("dup");

        assertThatThrownBy(() -> JavaModelChecker.verify(new DanglingLeadsToSpec()))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("nonExistent");

        assertThatThrownBy(() -> JavaModelChecker.verify(new BadGoalSignatureStringSpec()))
                .isInstanceOf(IllegalArgumentException.class);

        assertThatThrownBy(() -> JavaModelChecker.verify(new BadGoalSignatureTwoArgsSpec()))
                .isInstanceOf(IllegalArgumentException.class);

        VerificationReport<SimpleState> unreachableReport = JavaModelChecker.verify(new UnreachableGoalSpec());
        assertThat(unreachableReport.passed()).isTrue();
        assertThat(unreachableReport.goalTraces()).containsKey("reachable");
        assertThat(unreachableReport.goalTraces()).doesNotContainKey("unreachable");
    }

    // -------------------------------------------------------------------------
    // REQ-CORE-005 Negative: Initial-State Invariant Failure & Throwing Invariant
    // -------------------------------------------------------------------------

    @VerifiedWorkflow
    static class InitialStateInvariantFailsSpec {
        @InitialState
        public SimpleState initial() {
            return new SimpleState(-1);
        }

        @Invariant("mustBeNonNegative")
        public boolean mustBeNonNegative(SimpleState s) {
            return s.v() >= 0;
        }
    }

    @VerifiedWorkflow
    static class ThrowingInvariantSpec {
        @InitialState
        public SimpleState initial() {
            return new SimpleState(0);
        }

        @Invariant("explodingInvariant")
        public boolean explodingInvariant(SimpleState s) {
            throw new IllegalStateException("invariant exploded");
        }
    }

    @Test
    void catchesInitialStateInvariantFailureAndException() {
        VerificationReport<SimpleState> initFail = JavaModelChecker.verify(new InitialStateInvariantFailsSpec());
        assertThat(initFail.passed()).isFalse();
        Violation v = initFail.violations().stream()
                .filter(vio -> vio.kind() == Violation.Kind.INVARIANT)
                .findFirst()
                .orElseThrow();
        assertThat(v.propertyName()).isEqualTo("mustBeNonNegative");
        assertThat(v.prefix().initialState()).isEqualTo(new SimpleState(-1));
        assertThat(v.prefix().steps()).isEmpty();
        assertThatThrownBy(initFail::assertPassed)
                .isInstanceOf(AssertionError.class)
                .hasMessageContaining("mustBeNonNegative");

        // Throwing invariant MUST NOT be swallowed (must fail verification or propagate non-UOE exception)
        try {
            VerificationReport<SimpleState> report = JavaModelChecker.verify(new ThrowingInvariantSpec());
            assertThat(report.passed()).isFalse();
            assertThat(report.violations()).isNotEmpty();
        } catch (UnsupportedOperationException uoe) {
            throw uoe; // Must stay Red against unimplemented stubs
        } catch (RuntimeException expected) {
            // Propagating the invariant failure is acceptable as long as it is never swallowed
            assertThat(expected.getMessage() + (expected.getCause() != null ? expected.getCause().getMessage() : ""))
                    .contains("invariant exploded");
        }
    }

    // -------------------------------------------------------------------------
    // ADV-CORE-06: maxStates = 1 Boundary & Non-Positive Rejection
    // -------------------------------------------------------------------------

    @VerifiedWorkflow
    static class OneStateSpec {
        @InitialState
        public SimpleState initial() {
            return new SimpleState(0);
        }

        @Action
        public StepResult<SimpleState, AdvEffect> stay(SimpleState s) {
            return StepResult.noOp(s, "stay");
        }
    }

    @VerifiedWorkflow
    static class TwoStateSpec {
        @InitialState
        public SimpleState initial() {
            return new SimpleState(0);
        }

        @Action
        public StepResult<SimpleState, AdvEffect> move(SimpleState s) {
            return s.v() == 0 ? StepResult.of(new SimpleState(1), "to1") : StepResult.disabled();
        }
    }

    @Test
    void handlesMaxStatesOneAndNonPositive() {
        VerificationReport<SimpleState> oneOk = JavaModelChecker.verify(
                new OneStateSpec(), new VerificationOptions(1, true, true));
        assertThat(oneOk.passed()).isTrue();
        assertThat(oneOk.distinctStates()).isEqualTo(1);

        VerificationReport<SimpleState> twoLimit = JavaModelChecker.verify(
                new TwoStateSpec(), new VerificationOptions(1, true, true));
        assertThat(twoLimit.passed()).isFalse();
        assertThat(twoLimit.distinctStates()).isLessThanOrEqualTo(1);
        assertThat(twoLimit.violations()).anyMatch(v -> v.kind() == Violation.Kind.STATE_LIMIT);

        assertThatThrownBy(() -> JavaModelChecker.verify(
                        new OneStateSpec(), new VerificationOptions(0, true, true)))
                .isInstanceOf(IllegalArgumentException.class);

        assertThatThrownBy(() -> JavaModelChecker.verify(
                        new OneStateSpec(), new VerificationOptions(-5, true, true)))
                .isInstanceOf(IllegalArgumentException.class);
    }

    // -------------------------------------------------------------------------
    // REQ-CORE-007 Negative: Idempotent Action Becoming Disabled/Null on 2nd Call
    // -------------------------------------------------------------------------

    @VerifiedWorkflow
    static class IdempotentBecomesDisabledSpec {
        @InitialState
        public SimpleState initial() {
            return new SimpleState(0);
        }

        @Action(idempotent = true)
        public StepResult<SimpleState, AdvEffect> oneShot(SimpleState s) {
            if (s.v() == 0) {
                return StepResult.of(new SimpleState(1), "first");
            }
            return StepResult.disabled();
        }
    }

    @VerifiedWorkflow
    static class IdempotentBecomesNullSpec {
        @InitialState
        public SimpleState initial() {
            return new SimpleState(0);
        }

        @Action(idempotent = true)
        public StepResult<SimpleState, AdvEffect> oneShotNull(SimpleState s) {
            if (s.v() == 0) {
                return StepResult.of(new SimpleState(1), "first");
            }
            return null;
        }
    }

    @Test
    void catchesIdempotentActionBecomingDisabledOnSecondCall() {
        VerificationReport<SimpleState> disabledRep = JavaModelChecker.verify(new IdempotentBecomesDisabledSpec());
        assertThat(disabledRep.passed()).isFalse();
        assertThat(disabledRep.violations()).anyMatch(v -> v.kind() == Violation.Kind.IDEMPOTENCE);

        VerificationReport<SimpleState> nullRep = JavaModelChecker.verify(new IdempotentBecomesNullSpec());
        assertThat(nullRep.passed()).isFalse();
        assertThat(nullRep.violations()).anyMatch(v -> v.kind() == Violation.Kind.IDEMPOTENCE);
    }

    // -------------------------------------------------------------------------
    // ADV-CORE-07: Hidden Shared Static State Drift
    // -------------------------------------------------------------------------

    @VerifiedWorkflow
    static class HiddenStaticDriftSpec {
        static int calls = 0;

        @InitialState
        public SimpleState initial() {
            return new SimpleState(0);
        }

        @Action(idempotent = true)
        public StepResult<SimpleState, AdvEffect> drifter(SimpleState s) {
            calls++;
            return StepResult.of(new SimpleState(calls), "drifted-" + calls);
        }
    }

    @Test
    void catchesHiddenSharedStaticStateDrift() {
        HiddenStaticDriftSpec.calls = 0;
        VerificationReport<SimpleState> report = JavaModelChecker.verify(
                new HiddenStaticDriftSpec(), new VerificationOptions(20, true, true));

        assertThat(report.passed()).isFalse();
        assertThat(report.violations()).anyMatch(v -> v.kind() == Violation.Kind.IDEMPOTENCE);
    }

    // -------------------------------------------------------------------------
    // ADV-CORE-08: Deterministic Reflection Ordering
    // -------------------------------------------------------------------------

    record MultiActionState(String stage, int score) {}

    @VerifiedWorkflow(name = "DeterminismCheck")
    static class NonAlphabeticalActionsSpec {
        @InitialState
        public MultiActionState initial() {
            return new MultiActionState("START", 0);
        }

        @Action
        public StepResult<MultiActionState, AdvEffect> zeta(MultiActionState s) {
            return "START".equals(s.stage())
                    ? StepResult.of(new MultiActionState("Z", 1), "z")
                    : StepResult.disabled();
        }

        @Action
        public StepResult<MultiActionState, AdvEffect> alpha(MultiActionState s) {
            return "START".equals(s.stage())
                    ? StepResult.of(new MultiActionState("A", 1), "a")
                    : StepResult.disabled();
        }

        @Action
        public StepResult<MultiActionState, AdvEffect> mu(MultiActionState s) {
            return "A".equals(s.stage()) || "Z".equals(s.stage())
                    ? StepResult.of(new MultiActionState("MID", s.score() + 1), "m")
                    : StepResult.disabled();
        }

        @Action
        public StepResult<MultiActionState, AdvEffect> beta(MultiActionState s) {
            return "START".equals(s.stage())
                    ? StepResult.of(new MultiActionState("B", 1), "b")
                    : StepResult.disabled();
        }

        @Action
        public StepResult<MultiActionState, AdvEffect> omega(MultiActionState s) {
            return "MID".equals(s.stage()) || "B".equals(s.stage())
                    ? StepResult.of(new MultiActionState("DONE", s.score() + 1), "done")
                    : StepResult.disabled();
        }

        @Action
        public StepResult<MultiActionState, AdvEffect> delta(MultiActionState s) {
            return "B".equals(s.stage())
                    ? StepResult.of(new MultiActionState("MID", 2), "d")
                    : StepResult.disabled();
        }

        @Goal("reach_done")
        public boolean reachDone(MultiActionState s) {
            return "DONE".equals(s.stage());
        }

        @Goal("reach_mid")
        public boolean reachMid(MultiActionState s) {
            return "MID".equals(s.stage());
        }
    }

    @Test
    void deterministicReflectionOrdering() {
        VerificationReport<MultiActionState> baseline = JavaModelChecker.verify(new NonAlphabeticalActionsSpec());
        assertThat(baseline.passed()).isTrue();
        String baselineMermaid = baseline.graph().toMermaidDiagram();
        assertThat(baselineMermaid).startsWith("stateDiagram-v2");

        for (int run = 0; run < 4; run++) {
            VerificationReport<MultiActionState> current = JavaModelChecker.verify(new NonAlphabeticalActionsSpec());
            assertThat(current.distinctStates()).isEqualTo(baseline.distinctStates());
            assertThat(current.totalTransitions()).isEqualTo(baseline.totalTransitions());
            assertThat(current.graph().statesById()).isEqualTo(baseline.graph().statesById());
            assertThat(current.goalTraces().keySet()).isEqualTo(baseline.goalTraces().keySet());
            for (String goalName : baseline.goalTraces().keySet()) {
                ExecutionTrace<MultiActionState> baseTrace = baseline.goalTraces().get(goalName);
                ExecutionTrace<MultiActionState> curTrace = current.goalTraces().get(goalName);
                assertThat(curTrace.initialState()).isEqualTo(baseTrace.initialState());
                assertThat(curTrace.steps().stream().map(TraceStep::actionName).toList())
                        .isEqualTo(baseTrace.steps().stream().map(TraceStep::actionName).toList());
                assertThat(curTrace.steps().stream().map(TraceStep::resultingState).toList())
                        .isEqualTo(baseTrace.steps().stream().map(TraceStep::resultingState).toList());
            }
            assertThat(current.graph().toMermaidDiagram()).isEqualTo(baselineMermaid);
        }
    }

    // -------------------------------------------------------------------------
    // REQ-CORE-010 Negative: All Corruption Modes in TraceConformanceVerifier
    // -------------------------------------------------------------------------

    @VerifiedWorkflow
    static class LinearWithBranchSpec {
        @InitialState
        public SimpleState initial() {
            return new SimpleState(0);
        }

        @Action
        public StepResult<SimpleState, AdvEffect> stepOne(SimpleState s) {
            return s.v() == 0 ? StepResult.of(new SimpleState(1), "0->1") : StepResult.disabled();
        }

        @Action
        public StepResult<SimpleState, AdvEffect> stepTwo(SimpleState s) {
            return s.v() == 1 ? StepResult.of(new SimpleState(2), "1->2") : StepResult.disabled();
        }

        @Action
        public StepResult<SimpleState, AdvEffect> stepThree(SimpleState s) {
            return s.v() == 2 ? StepResult.of(new SimpleState(3), "2->3") : StepResult.disabled();
        }

        @Action
        public StepResult<SimpleState, AdvEffect> sideBranch(SimpleState s) {
            return s.v() == 0 ? StepResult.of(new SimpleState(99), "0->99") : StepResult.disabled();
        }
    }

    @Test
    void traceConformanceRejectsAllFiveCorruptionModes() {
        VerificationReport<SimpleState> report = JavaModelChecker.verify(new LinearWithBranchSpec());
        assertThat(report.passed()).isTrue();

        List<ObservedStep<SimpleState>> validTrace = List.of(
                ObservedStep.of("stepOne", new SimpleState(1)),
                ObservedStep.of("stepTwo", new SimpleState(2)),
                ObservedStep.of("stepThree", new SimpleState(3)));

        // Sanity positive check
        TraceConformanceVerifier.ConformanceResult validRes = TraceConformanceVerifier.verify(
                report.graph(), new SimpleState(0), validTrace);
        assertThat(validRes.valid()).isTrue();
        assertThat(validRes.validatedSteps()).isEqualTo(3);

        // Mode 1: wrong initialState
        TraceConformanceVerifier.ConformanceResult wrongInit = TraceConformanceVerifier.verify(
                report.graph(), new SimpleState(1), validTrace);
        assertThat(wrongInit.valid()).isFalse();
        assertThat(wrongInit.validatedSteps()).isEqualTo(0);
        assertThat(wrongInit.message()).isNotBlank();

        // Mode 2: swapped adjacent steps (stepTwo before stepOne -> fails at index 0)
        List<ObservedStep<SimpleState>> swapped = List.of(
                ObservedStep.of("stepTwo", new SimpleState(2)),
                ObservedStep.of("stepOne", new SimpleState(1)),
                ObservedStep.of("stepThree", new SimpleState(3)));
        TraceConformanceVerifier.ConformanceResult swappedRes = TraceConformanceVerifier.verify(
                report.graph(), new SimpleState(0), swapped);
        assertThat(swappedRes.valid()).isFalse();
        assertThat(swappedRes.message()).contains("0");

        // Mode 3: missing intermediate step (0 -> 1 then directly 1 -> 3 -> fails at index 1)
        List<ObservedStep<SimpleState>> missingMiddle = List.of(
                ObservedStep.of("stepOne", new SimpleState(1)),
                ObservedStep.of("stepThree", new SimpleState(3)));
        TraceConformanceVerifier.ConformanceResult missingRes = TraceConformanceVerifier.verify(
                report.graph(), new SimpleState(0), missingMiddle);
        assertThat(missingRes.valid()).isFalse();
        assertThat(missingRes.message()).contains("1");

        // Mode 4: tampered resultingState to another state THAT EXISTS in graph (99) -> fails at index 1
        List<ObservedStep<SimpleState>> tamperedState = List.of(
                ObservedStep.of("stepOne", new SimpleState(1)),
                ObservedStep.of("stepTwo", new SimpleState(99)));
        TraceConformanceVerifier.ConformanceResult tamperedRes = TraceConformanceVerifier.verify(
                report.graph(), new SimpleState(0), tamperedState);
        assertThat(tamperedRes.valid()).isFalse();
        assertThat(tamperedRes.message()).contains("1");

        // Mode 5: valid (fromState, toState) delta 0->1 with spoofed actionName -> fails at index 0
        List<ObservedStep<SimpleState>> spoofedAction = List.of(
                ObservedStep.of("sideBranch", new SimpleState(1)),
                ObservedStep.of("stepTwo", new SimpleState(2)));
        TraceConformanceVerifier.ConformanceResult spoofedRes = TraceConformanceVerifier.verify(
                report.graph(), new SimpleState(0), spoofedAction);
        assertThat(spoofedRes.valid()).isFalse();
        assertThat(spoofedRes.message()).contains("0");

        // Mode 6: unknown state not in graph (no NPE!) -> fails at index 1
        List<ObservedStep<SimpleState>> unknownState = List.of(
                ObservedStep.of("stepOne", new SimpleState(1)),
                ObservedStep.of("stepTwo", new SimpleState(999)));
        TraceConformanceVerifier.ConformanceResult unknownRes = TraceConformanceVerifier.verify(
                report.graph(), new SimpleState(0), unknownState);
        assertThat(unknownRes.valid()).isFalse();
        assertThat(unknownRes.message()).contains("1");
    }
}
