package io.verifiedworkflow.core;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.verifiedworkflow.core.annotation.Action;
import io.verifiedworkflow.core.annotation.AlwaysEventually;
import io.verifiedworkflow.core.annotation.Eventually;
import io.verifiedworkflow.core.annotation.EventuallyAlways;
import io.verifiedworkflow.core.annotation.Fairness;
import io.verifiedworkflow.core.annotation.InitialState;
import io.verifiedworkflow.core.annotation.LeadsTo;
import io.verifiedworkflow.core.annotation.StatePredicate;
import io.verifiedworkflow.core.annotation.VerifiedWorkflow;
import io.verifiedworkflow.core.effect.Effect;
import io.verifiedworkflow.core.effect.StepResult;
import io.verifiedworkflow.core.engine.JavaModelChecker;
import io.verifiedworkflow.core.engine.LivenessChecker;
import io.verifiedworkflow.core.engine.StateGraph;
import io.verifiedworkflow.core.engine.TraceStep;
import io.verifiedworkflow.core.engine.TransitionEdge;
import io.verifiedworkflow.core.engine.VerificationReport;
import io.verifiedworkflow.core.engine.Violation;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;

/**
 * Independent adversarial and soundness verification suite for Phase 8:
 * REQ-V2-TLA-003 through REQ-V2-TLA-006 and all 8 soundness traps ADV-V2-SF-01 through ADV-V2-SF-08.
 */
class StrongFairnessAndLtlAdversarialTest {

    sealed interface SfEffect extends Effect {
        record Tick() implements SfEffect {}
    }

    enum Node {
        A,
        B,
        D,
        Q,
        P_START,
        P1,
        P2,
        NON_P,
        DEAD,
        START_P,
        A_DONE_P,
        LOOP_P,
        LOOP_NON_P
    }

    record NodeState(Node phase) {}

    // -------------------------------------------------------------------------
    // REQ-V2-TLA-003 (Positive): Backwards-compatible fairness resolution
    // -------------------------------------------------------------------------

    @VerifiedWorkflow(name = "FairnessResolutionSpec")
    static class FairnessResolutionSpec {
        @InitialState
        public NodeState initial() {
            return new NodeState(Node.A);
        }

        @Action(name = "strongExplicit", fairness = Fairness.STRONG, fairGroup = "gStrong")
        public StepResult<NodeState, SfEffect> strongExplicit(NodeState s) {
            return s.phase() == Node.A ? StepResult.of(new NodeState(Node.B), "strong") : StepResult.disabled();
        }

        @Action(name = "weakExplicit", fairness = Fairness.WEAK, fairGroup = "gSharedWeak")
        public StepResult<NodeState, SfEffect> weakExplicit(NodeState s) {
            return s.phase() == Node.A ? StepResult.of(new NodeState(Node.D), "weak") : StepResult.disabled();
        }

        @Action(name = "legacyFairTrue", fair = true, fairGroup = "gSharedWeak")
        public StepResult<NodeState, SfEffect> legacyFairTrue(NodeState s) {
            return s.phase() == Node.D ? StepResult.of(new NodeState(Node.Q), "legacyWeak") : StepResult.disabled();
        }

        @Action(name = "unfairDefault")
        public StepResult<NodeState, SfEffect> unfairDefault(NodeState s) {
            return s.phase() == Node.A ? StepResult.of(new NodeState(Node.NON_P), "unfair") : StepResult.disabled();
        }

        @Action(name = "strongOverridesLegacy", fair = true, fairness = Fairness.STRONG, fairGroup = "gOverride")
        public StepResult<NodeState, SfEffect> strongOverridesLegacy(NodeState s) {
            return s.phase() == Node.B ? StepResult.of(new NodeState(Node.Q), "override") : StepResult.disabled();
        }
    }

    @Test
    void resolvesFairnessModesAndBooleanFairFlag() {
        VerificationReport<NodeState> report = JavaModelChecker.verify(new FairnessResolutionSpec());

        assertThat(report.passed()).isTrue();
        assertThat(report.violations()).isEmpty();

        StateGraph<NodeState> graph = report.graph();
        Map<String, TransitionEdge<NodeState>> byAction = graph.statesById().stream()
                .flatMap(st -> graph.outgoing(st).stream())
                .collect(Collectors.toMap(TransitionEdge::actionName, e -> e));

        assertThat(byAction).containsKeys(
                "strongExplicit", "weakExplicit", "legacyFairTrue", "unfairDefault", "strongOverridesLegacy");

        assertThat(byAction.get("strongExplicit").fairness()).isEqualTo(Fairness.STRONG);
        assertThat(byAction.get("strongExplicit").fairGroup()).isEqualTo("gStrong");

        assertThat(byAction.get("weakExplicit").fairness()).isEqualTo(Fairness.WEAK);
        assertThat(byAction.get("weakExplicit").fairGroup()).isEqualTo("gSharedWeak");

        assertThat(byAction.get("legacyFairTrue").fairness()).isEqualTo(Fairness.WEAK);
        assertThat(byAction.get("legacyFairTrue").fairGroup()).isEqualTo("gSharedWeak");

        assertThat(byAction.get("unfairDefault").fairness()).isEqualTo(Fairness.NONE);
        assertThat(byAction.get("unfairDefault").fairGroup()).isNull();

        assertThat(byAction.get("strongOverridesLegacy").fairness()).isEqualTo(Fairness.STRONG);
        assertThat(byAction.get("strongOverridesLegacy").fairGroup()).isEqualTo("gOverride");
    }

    // -------------------------------------------------------------------------
    // REQ-V2-TLA-003 (Negative) / ADV-V2-SF-07: Conflicting fairness modes
    // -------------------------------------------------------------------------

    @VerifiedWorkflow
    static class ConflictingExplicitWeakAndStrongSpec {
        @InitialState
        public NodeState initial() {
            return new NodeState(Node.A);
        }

        @Action(fairness = Fairness.WEAK, fairGroup = "lock")
        public StepResult<NodeState, SfEffect> acquireWeak(NodeState s) {
            return s.phase() == Node.A ? StepResult.of(new NodeState(Node.B), "w") : StepResult.disabled();
        }

        @Action(fairness = Fairness.STRONG, fairGroup = "lock")
        public StepResult<NodeState, SfEffect> acquireStrong(NodeState s) {
            return s.phase() == Node.B ? StepResult.of(new NodeState(Node.Q), "s") : StepResult.disabled();
        }
    }

    @VerifiedWorkflow
    static class ConflictingLegacyFairAndStrongSpec {
        @InitialState
        public NodeState initial() {
            return new NodeState(Node.A);
        }

        @Action(fair = true, fairGroup = "lock")
        public StepResult<NodeState, SfEffect> acquireLegacy(NodeState s) {
            return s.phase() == Node.A ? StepResult.of(new NodeState(Node.B), "legacy") : StepResult.disabled();
        }

        @Action(fairness = Fairness.STRONG, fairGroup = "lock")
        public StepResult<NodeState, SfEffect> acquireStrong(NodeState s) {
            return s.phase() == Node.B ? StepResult.of(new NodeState(Node.Q), "s") : StepResult.disabled();
        }
    }

    @Test
    void rejectsConflictingFairnessModesInSameFairGroup() {
        assertThatThrownBy(() -> JavaModelChecker.verify(new ConflictingExplicitWeakAndStrongSpec()))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("lock")
                .satisfies(ex -> {
                    String upper = ex.getMessage().toUpperCase();
                    assertThat(upper).contains("WEAK").contains("STRONG");
                });

        assertThatThrownBy(() -> JavaModelChecker.verify(new ConflictingLegacyFairAndStrongSpec()))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("lock")
                .satisfies(ex -> {
                    String upper = ex.getMessage().toUpperCase();
                    assertThat(upper).contains("WEAK").contains("STRONG");
                });
    }

    // -------------------------------------------------------------------------
    // REQ-V2-TLA-004 (Positive) / ADV-V2-SF-02: SF vs WF Strict Separation
    // -------------------------------------------------------------------------

    /**
     * Cycle A <-> B with WF(bToA) preventing TLA+ stuttering stall at B (REQ-V2-TLA-004 & SRS-TVJ-002 Section 5.1);
     * escape A -> Q enabled ONLY at A (WEAK). Still fails because WF(bToA) is fulfilled inside {A, B}
     * and WF(escape) is disabled at B.
     */
    @VerifiedWorkflow
    @LeadsTo(from = "inA", to = "inQ")
    static class SeparationWeakSpec {
        @InitialState
        public NodeState initial() {
            return new NodeState(Node.A);
        }

        @Action
        public StepResult<NodeState, SfEffect> aToB(NodeState s) {
            return s.phase() == Node.A ? StepResult.of(new NodeState(Node.B), "a->b") : StepResult.disabled();
        }

        // WF(bToA) rules out TLA+ implicit stuttering <A, B, B, ...> at B (REQ-V2-TLA-004 & SRS-TVJ-002 Section 5.1)
        @Action(fairness = Fairness.WEAK, fairGroup = "bToA")
        public StepResult<NodeState, SfEffect> bToA(NodeState s) {
            return s.phase() == Node.B ? StepResult.of(new NodeState(Node.A), "b->a") : StepResult.disabled();
        }

        @Action(fairness = Fairness.WEAK, fairGroup = "escape")
        public StepResult<NodeState, SfEffect> escape(NodeState s) {
            return s.phase() == Node.A ? StepResult.of(new NodeState(Node.Q), "a->q") : StepResult.disabled();
        }

        @StatePredicate("inA")
        public boolean inA(NodeState s) {
            return s.phase() == Node.A;
        }

        @StatePredicate("inQ")
        public boolean inQ(NodeState s) {
            return s.phase() == Node.Q;
        }

        @Eventually("reachesQ")
        public boolean reachesQ(NodeState s) {
            return s.phase() == Node.Q;
        }
    }

    /** Identical graph to SeparationWeakSpec, except escape uses Fairness.STRONG. */
    @VerifiedWorkflow
    @LeadsTo(from = "inA", to = "inQ")
    static class SeparationStrongSpec {
        @InitialState
        public NodeState initial() {
            return new NodeState(Node.A);
        }

        @Action
        public StepResult<NodeState, SfEffect> aToB(NodeState s) {
            return s.phase() == Node.A ? StepResult.of(new NodeState(Node.B), "a->b") : StepResult.disabled();
        }

        // WF(bToA) rules out TLA+ implicit stuttering <A, B, B, ...> at B (REQ-V2-TLA-004 & SRS-TVJ-002 Section 5.1)
        @Action(fairness = Fairness.WEAK, fairGroup = "bToA")
        public StepResult<NodeState, SfEffect> bToA(NodeState s) {
            return s.phase() == Node.B ? StepResult.of(new NodeState(Node.A), "b->a") : StepResult.disabled();
        }

        @Action(fairness = Fairness.STRONG, fairGroup = "escape")
        public StepResult<NodeState, SfEffect> escape(NodeState s) {
            return s.phase() == Node.A ? StepResult.of(new NodeState(Node.Q), "a->q") : StepResult.disabled();
        }

        @StatePredicate("inA")
        public boolean inA(NodeState s) {
            return s.phase() == Node.A;
        }

        @StatePredicate("inQ")
        public boolean inQ(NodeState s) {
            return s.phase() == Node.Q;
        }

        @Eventually("reachesQ")
        public boolean reachesQ(NodeState s) {
            return s.phase() == Node.Q;
        }
    }

    /** Cyclic version: Q -unfair-> A <-> B (with WF bToA) and A -SF-> Q passes @AlwaysEventually(Q). */
    @VerifiedWorkflow
    static class CyclicSeparationStrongSpec {
        @InitialState
        public NodeState initial() {
            return new NodeState(Node.A);
        }

        @Action
        public StepResult<NodeState, SfEffect> aToB(NodeState s) {
            return s.phase() == Node.A ? StepResult.of(new NodeState(Node.B), "a->b") : StepResult.disabled();
        }

        // WF(bToA) rules out TLA+ implicit stuttering <A, B, B, ...> at B (REQ-V2-TLA-004 & SRS-TVJ-002 Section 5.1)
        @Action(fairness = Fairness.WEAK, fairGroup = "bToA")
        public StepResult<NodeState, SfEffect> bToA(NodeState s) {
            return s.phase() == Node.B ? StepResult.of(new NodeState(Node.A), "b->a") : StepResult.disabled();
        }

        @Action(fairness = Fairness.STRONG, fairGroup = "escape")
        public StepResult<NodeState, SfEffect> escape(NodeState s) {
            return s.phase() == Node.A ? StepResult.of(new NodeState(Node.Q), "a->q") : StepResult.disabled();
        }

        @Action
        public StepResult<NodeState, SfEffect> restart(NodeState s) {
            return s.phase() == Node.Q ? StepResult.of(new NodeState(Node.A), "q->a") : StepResult.disabled();
        }

        @AlwaysEventually("visitsQ")
        public boolean visitsQ(NodeState s) {
            return s.phase() == Node.Q;
        }
    }

    @Test
    void strongFairnessPassesWhereWeakFairnessFails() {
        VerificationReport<NodeState> weakReport = JavaModelChecker.verify(new SeparationWeakSpec());
        assertThat(weakReport.passed()).isFalse();
        assertThat(weakReport.violations())
                .extracting(Violation::kind)
                .contains(Violation.Kind.LIVENESS, Violation.Kind.LEADS_TO);

        VerificationReport<NodeState> strongReport = JavaModelChecker.verify(new SeparationStrongSpec());
        assertThat(strongReport.passed()).isTrue();
        assertThat(strongReport.violations()).isEmpty();

        VerificationReport<NodeState> cyclicStrong = JavaModelChecker.verify(new CyclicSeparationStrongSpec());
        assertThat(cyclicStrong.passed()).isTrue();
        assertThat(cyclicStrong.violations()).isEmpty();

        // Direct LivenessChecker v2 overload verification on the same graph
        List<Violation> directWeak = LivenessChecker.checkEventually(
                strongReport.graph(),
                "directEv",
                s -> s.phase() == Node.Q,
                Map.of("escape", Fairness.WEAK, "bToA", Fairness.WEAK));
        assertThat(directWeak).hasSize(1);
        assertThat(directWeak.get(0).kind()).isEqualTo(Violation.Kind.LIVENESS);

        List<Violation> directStrong = LivenessChecker.checkEventually(
                strongReport.graph(),
                "directEv",
                s -> s.phase() == Node.Q,
                Map.of("escape", Fairness.STRONG, "bToA", Fairness.WEAK));
        assertThat(directStrong).isEmpty();
    }

    // -------------------------------------------------------------------------
    // REQ-V2-TLA-004 (Negative) / ADV-V2-SF-01: Recursive Emerson-Lei Sub-Cycle Trap
    // -------------------------------------------------------------------------

    /**
     * Maximal SCC C = {A, B, D} in V_!Q:
     *   A -> B (unfair), B -> D (unfair), D -> B (unfair), D -> A (unfair)
     *   A --SF--> Q (enabled ONLY at A, disabled at B and D).
     * Removing A leaves infinite sub-cycle B <-> D inside C -> MUST FAIL!
     */
    @VerifiedWorkflow
    static class RecursiveSubCycleTrapSpec {
        @InitialState
        public NodeState initial() {
            return new NodeState(Node.A);
        }

        @Action
        public StepResult<NodeState, SfEffect> aToB(NodeState s) {
            return s.phase() == Node.A ? StepResult.of(new NodeState(Node.B), "a->b") : StepResult.disabled();
        }

        @Action
        public StepResult<NodeState, SfEffect> bToD(NodeState s) {
            return s.phase() == Node.B ? StepResult.of(new NodeState(Node.D), "b->d") : StepResult.disabled();
        }

        @Action
        public StepResult<NodeState, SfEffect> dToB(NodeState s) {
            return s.phase() == Node.D ? StepResult.of(new NodeState(Node.B), "d->b") : StepResult.disabled();
        }

        @Action
        public StepResult<NodeState, SfEffect> dToA(NodeState s) {
            return s.phase() == Node.D ? StepResult.of(new NodeState(Node.A), "d->a") : StepResult.disabled();
        }

        @Action(fairness = Fairness.STRONG, fairGroup = "sfEscape")
        public StepResult<NodeState, SfEffect> escapeAtA(NodeState s) {
            return s.phase() == Node.A ? StepResult.of(new NodeState(Node.Q), "a->q") : StepResult.disabled();
        }

        @Eventually("reachesQ")
        public boolean reachesQ(NodeState s) {
            return s.phase() == Node.Q;
        }
    }

    @Test
    void catchesRecursiveEmersonLeiSubCycleTrap() {
        VerificationReport<NodeState> report = JavaModelChecker.verify(new RecursiveSubCycleTrapSpec());

        assertThat(report.passed()).isFalse();
        assertThat(report.violations()).hasSize(1);
        Violation v = report.violations().get(0);
        assertThat(v.kind()).isEqualTo(Violation.Kind.LIVENESS);
        assertThat(v.propertyName()).isEqualTo("reachesQ");
        assertThat(v.cycle()).isNotEmpty();

        Set<Node> cyclePhases = v.cycle().stream()
                .map(step -> ((NodeState) step.resultingState()).phase())
                .collect(Collectors.toSet());
        assertThat(cyclePhases).isSubsetOf(Set.of(Node.B, Node.D));
        assertThat(cyclePhases).doesNotContain(Node.A, Node.Q);
        assertThat(cyclePhases).containsExactlyInAnyOrder(Node.B, Node.D);
    }

    // -------------------------------------------------------------------------
    // REQ-V2-TLA-004 (Negative) / ADV-V2-SF-03: SF Group Fulfilled Inside SCC
    // -------------------------------------------------------------------------

    /**
     * Cycle A --SF(gf)--> B --unfair--> A with additional escape A --SF(gf)--> Q.
     * Group gf has a non-stuttering edge A -> B INSIDE SCC {A, B}, so SF(gf) is satisfied
     * by looping (A -> B -> A)^omega without ever reaching Q -> MUST FAIL!
     */
    @VerifiedWorkflow
    static class SfFulfilledInsideSccSpec {
        @InitialState
        public NodeState initial() {
            return new NodeState(Node.A);
        }

        @Action(fairness = Fairness.STRONG, fairGroup = "gf")
        public StepResult<NodeState, SfEffect> stayInside(NodeState s) {
            return s.phase() == Node.A ? StepResult.of(new NodeState(Node.B), "a->b") : StepResult.disabled();
        }

        @Action(fairness = Fairness.STRONG, fairGroup = "gf")
        public StepResult<NodeState, SfEffect> escapeToQ(NodeState s) {
            return s.phase() == Node.A ? StepResult.of(new NodeState(Node.Q), "a->q") : StepResult.disabled();
        }

        @Action
        public StepResult<NodeState, SfEffect> backToA(NodeState s) {
            return s.phase() == Node.B ? StepResult.of(new NodeState(Node.A), "b->a") : StepResult.disabled();
        }

        @Eventually("reachesQ")
        public boolean reachesQ(NodeState s) {
            return s.phase() == Node.Q;
        }
    }

    @Test
    void catchesSfFulfilledInsideScc() {
        VerificationReport<NodeState> report = JavaModelChecker.verify(new SfFulfilledInsideSccSpec());

        // Confirm the engine actually resolved Fairness.STRONG on group "gf" (never silently ignored)
        assertThat(report.graph().outgoing(new NodeState(Node.A)))
                .filteredOn(e -> "gf".equals(e.fairGroup()))
                .hasSize(2)
                .allSatisfy(e -> assertThat(e.fairness()).isEqualTo(Fairness.STRONG));

        assertThat(report.passed()).isFalse();
        assertThat(report.violations()).hasSize(1);
        Violation v = report.violations().get(0);
        assertThat(v.kind()).isEqualTo(Violation.Kind.LIVENESS);
        assertThat(v.propertyName()).isEqualTo("reachesQ");
        assertThat(v.cycle()).isNotEmpty();

        Set<Node> cyclePhases = v.cycle().stream()
                .map(step -> ((NodeState) step.resultingState()).phase())
                .collect(Collectors.toSet());
        assertThat(cyclePhases).isSubsetOf(Set.of(Node.A, Node.B));
    }

    // -------------------------------------------------------------------------
    // ADV-V2-SF-04: Combined WF + SF Multi-Pass Interaction (Cases A, B, C)
    // -------------------------------------------------------------------------

    /**
     * Case A (PASS): SCC {A, B, D} with SF(gs) at A -> Q, and WF(gw) at B -> Q and D -> Q (disabled at A).
     * Pass 1 (SF) eliminates A; Pass 2 (WF on {B, D}) eliminates {B, D}.
     */
    @VerifiedWorkflow
    static class CombinedSfThenWfPassSpec {
        @InitialState
        public NodeState initial() {
            return new NodeState(Node.A);
        }

        @Action
        public StepResult<NodeState, SfEffect> aToB(NodeState s) {
            return s.phase() == Node.A ? StepResult.of(new NodeState(Node.B), "a->b") : StepResult.disabled();
        }

        @Action
        public StepResult<NodeState, SfEffect> bToD(NodeState s) {
            return s.phase() == Node.B ? StepResult.of(new NodeState(Node.D), "b->d") : StepResult.disabled();
        }

        @Action
        public StepResult<NodeState, SfEffect> dToB(NodeState s) {
            return s.phase() == Node.D ? StepResult.of(new NodeState(Node.B), "d->b") : StepResult.disabled();
        }

        @Action
        public StepResult<NodeState, SfEffect> dToA(NodeState s) {
            return s.phase() == Node.D ? StepResult.of(new NodeState(Node.A), "d->a") : StepResult.disabled();
        }

        @Action(fairness = Fairness.STRONG, fairGroup = "gs")
        public StepResult<NodeState, SfEffect> sfAtA(NodeState s) {
            return s.phase() == Node.A ? StepResult.of(new NodeState(Node.Q), "a->q") : StepResult.disabled();
        }

        @Action(fairness = Fairness.WEAK, fairGroup = "gw")
        public StepResult<NodeState, SfEffect> wfAtBandD(NodeState s) {
            return (s.phase() == Node.B || s.phase() == Node.D)
                    ? StepResult.of(new NodeState(Node.Q), "bd->q")
                    : StepResult.disabled();
        }

        @Eventually("reachesQ")
        public boolean reachesQ(NodeState s) {
            return s.phase() == Node.Q;
        }
    }

    /**
     * Case B (FAIL): Same as Case A except WF(gw) is enabled ONLY at B (disabled at both A and D).
     * Pass 1 (SF) eliminates A; Pass 2 on {B, D} finds gw disabled at D -> sub-cycle B <-> D survives!
     */
    @VerifiedWorkflow
    static class CombinedSfThenWfFailSpec {
        @InitialState
        public NodeState initial() {
            return new NodeState(Node.A);
        }

        @Action
        public StepResult<NodeState, SfEffect> aToB(NodeState s) {
            return s.phase() == Node.A ? StepResult.of(new NodeState(Node.B), "a->b") : StepResult.disabled();
        }

        @Action
        public StepResult<NodeState, SfEffect> bToD(NodeState s) {
            return s.phase() == Node.B ? StepResult.of(new NodeState(Node.D), "b->d") : StepResult.disabled();
        }

        @Action
        public StepResult<NodeState, SfEffect> dToB(NodeState s) {
            return s.phase() == Node.D ? StepResult.of(new NodeState(Node.B), "d->b") : StepResult.disabled();
        }

        @Action
        public StepResult<NodeState, SfEffect> dToA(NodeState s) {
            return s.phase() == Node.D ? StepResult.of(new NodeState(Node.A), "d->a") : StepResult.disabled();
        }

        @Action(fairness = Fairness.STRONG, fairGroup = "gs")
        public StepResult<NodeState, SfEffect> sfAtA(NodeState s) {
            return s.phase() == Node.A ? StepResult.of(new NodeState(Node.Q), "a->q") : StepResult.disabled();
        }

        @Action(fairness = Fairness.WEAK, fairGroup = "gw")
        public StepResult<NodeState, SfEffect> wfAtBOnly(NodeState s) {
            return s.phase() == Node.B ? StepResult.of(new NodeState(Node.Q), "b->q") : StepResult.disabled();
        }

        @Eventually("reachesQ")
        public boolean reachesQ(NodeState s) {
            return s.phase() == Node.Q;
        }
    }

    /**
     * Case C (Chained SF — PASS): 3-node SCC {A, B, D} requiring two sequential SF passes + WF escape:
     *   Pass 1 on {A, B, D}: gs1 (A -> Q) is unfulfilled inside {A, B, D} -> removes A;
     *                        gs2 (B -> A, B -> Q) IS fulfilled inside {A, B, D} via B -> A, so B is NOT removed in Pass 1!
     *   Pass 2 on {B, D}:    A is gone, so gs2 is NOW unfulfilled inside {B, D} -> removes B!
     *   Pass 3 on {D}:       gw (D -> Q, WF) escapes singleton {D}!
     */
    @VerifiedWorkflow
    static class ChainedTwoPassSfSpec {
        @InitialState
        public NodeState initial() {
            return new NodeState(Node.A);
        }

        @Action
        public StepResult<NodeState, SfEffect> aToB(NodeState s) {
            return s.phase() == Node.A ? StepResult.of(new NodeState(Node.B), "a->b") : StepResult.disabled();
        }

        @Action
        public StepResult<NodeState, SfEffect> bToD(NodeState s) {
            return s.phase() == Node.B ? StepResult.of(new NodeState(Node.D), "b->d") : StepResult.disabled();
        }

        @Action
        public StepResult<NodeState, SfEffect> dToB(NodeState s) {
            return s.phase() == Node.D ? StepResult.of(new NodeState(Node.B), "d->b") : StepResult.disabled();
        }

        @Action
        public StepResult<NodeState, SfEffect> dToA(NodeState s) {
            return s.phase() == Node.D ? StepResult.of(new NodeState(Node.A), "d->a") : StepResult.disabled();
        }

        @Action(fairness = Fairness.STRONG, fairGroup = "gs1")
        public StepResult<NodeState, SfEffect> sf1AtA(NodeState s) {
            return s.phase() == Node.A ? StepResult.of(new NodeState(Node.Q), "a->q") : StepResult.disabled();
        }

        @Action(fairness = Fairness.STRONG, fairGroup = "gs2")
        public StepResult<NodeState, SfEffect> sf2InternalToA(NodeState s) {
            return s.phase() == Node.B ? StepResult.of(new NodeState(Node.A), "b->a") : StepResult.disabled();
        }

        @Action(fairness = Fairness.STRONG, fairGroup = "gs2")
        public StepResult<NodeState, SfEffect> sf2ExitToQ(NodeState s) {
            return s.phase() == Node.B ? StepResult.of(new NodeState(Node.Q), "b->q") : StepResult.disabled();
        }

        @Action(fairness = Fairness.WEAK, fairGroup = "gw")
        public StepResult<NodeState, SfEffect> wfAtD(NodeState s) {
            return s.phase() == Node.D ? StepResult.of(new NodeState(Node.Q), "d->q") : StepResult.disabled();
        }

        @Eventually("reachesQ")
        public boolean reachesQ(NodeState s) {
            return s.phase() == Node.Q;
        }
    }

    @Test
    void combinedWfAndSfMultiPassInteraction() {
        // Case A: SF eliminates A, then WF eliminates {B, D} -> PASS
        VerificationReport<NodeState> caseA = JavaModelChecker.verify(new CombinedSfThenWfPassSpec());
        assertThat(caseA.passed()).isTrue();
        assertThat(caseA.violations()).isEmpty();

        // Case B: SF eliminates A, WF disabled at D -> {B, D} survives -> FAIL
        VerificationReport<NodeState> caseB = JavaModelChecker.verify(new CombinedSfThenWfFailSpec());
        assertThat(caseB.passed()).isFalse();
        assertThat(caseB.violations()).hasSize(1);
        Violation vb = caseB.violations().get(0);
        assertThat(vb.kind()).isEqualTo(Violation.Kind.LIVENESS);
        assertThat(vb.cycle()).isNotEmpty();
        Set<Node> caseBCycle = vb.cycle().stream()
                .map(step -> ((NodeState) step.resultingState()).phase())
                .collect(Collectors.toSet());
        assertThat(caseBCycle).isSubsetOf(Set.of(Node.B, Node.D));
        assertThat(caseBCycle).doesNotContain(Node.A, Node.Q);

        // Case C: Chained 2-pass SF (gs1 removes A -> gs2 becomes unfulfilled and removes B -> gw escapes D) -> PASS
        VerificationReport<NodeState> caseC = JavaModelChecker.verify(new ChainedTwoPassSfSpec());
        assertThat(caseC.passed()).isTrue();
        assertThat(caseC.violations()).isEmpty();
    }

    // -------------------------------------------------------------------------
    // REQ-V2-TLA-005 (Positive) / ADV-V2-SF-05 Case C: @AlwaysEventually passes
    // -------------------------------------------------------------------------

    @VerifiedWorkflow
    static class AlwaysEventuallyWfPassSpec {
        @InitialState
        public NodeState initial() {
            return new NodeState(Node.P_START);
        }

        @Action
        public StepResult<NodeState, SfEffect> leaveP(NodeState s) {
            return s.phase() == Node.P_START
                    ? StepResult.of(new NodeState(Node.NON_P), "leaveP")
                    : StepResult.disabled();
        }

        @Action(fairness = Fairness.WEAK, fairGroup = "returnP")
        public StepResult<NodeState, SfEffect> returnToP(NodeState s) {
            return s.phase() == Node.NON_P
                    ? StepResult.of(new NodeState(Node.P_START), "returnP")
                    : StepResult.disabled();
        }

        @AlwaysEventually("visitsPInfinitelyOften")
        public boolean visitsPInfinitelyOften(NodeState s) {
            return s.phase() == Node.P_START;
        }
    }

    @VerifiedWorkflow
    static class AlwaysEventuallySfPassSpec {
        @InitialState
        public NodeState initial() {
            return new NodeState(Node.P_START);
        }

        @Action
        public StepResult<NodeState, SfEffect> leaveP(NodeState s) {
            return s.phase() == Node.P_START
                    ? StepResult.of(new NodeState(Node.A), "p->a")
                    : StepResult.disabled();
        }

        @Action
        public StepResult<NodeState, SfEffect> aToB(NodeState s) {
            return s.phase() == Node.A ? StepResult.of(new NodeState(Node.B), "a->b") : StepResult.disabled();
        }

        // WF(bToA) rules out TLA+ implicit stuttering <..., B, B, ...> at B (REQ-V2-TLA-004 & SRS-TVJ-002 Section 5.1)
        @Action(fairness = Fairness.WEAK, fairGroup = "bToA")
        public StepResult<NodeState, SfEffect> bToA(NodeState s) {
            return s.phase() == Node.B ? StepResult.of(new NodeState(Node.A), "b->a") : StepResult.disabled();
        }

        @Action(fairness = Fairness.STRONG, fairGroup = "returnP")
        public StepResult<NodeState, SfEffect> strongReturn(NodeState s) {
            return s.phase() == Node.A
                    ? StepResult.of(new NodeState(Node.P_START), "a->p")
                    : StepResult.disabled();
        }

        @AlwaysEventually("visitsPInfinitelyOften")
        public boolean visitsPInfinitelyOften(NodeState s) {
            return s.phase() == Node.P_START;
        }
    }

    @Test
    void alwaysEventuallyPassesWhenAllFairCyclesVisitP() {
        VerificationReport<NodeState> wfReport = JavaModelChecker.verify(new AlwaysEventuallyWfPassSpec());
        assertThat(wfReport.passed()).isTrue();
        assertThat(wfReport.violations()).isEmpty();

        VerificationReport<NodeState> sfReport = JavaModelChecker.verify(new AlwaysEventuallySfPassSpec());
        assertThat(sfReport.passed()).isTrue();
        assertThat(sfReport.violations()).isEmpty();

        // Direct LivenessChecker.checkAlwaysEventually verification
        List<Violation> directPass = LivenessChecker.checkAlwaysEventually(
                sfReport.graph(),
                "visitsPInfinitelyOften",
                s -> s.phase() == Node.P_START,
                Map.of("returnP", Fairness.STRONG, "bToA", Fairness.WEAK));
        assertThat(directPass).isEmpty();
    }

    // -------------------------------------------------------------------------
    // REQ-V2-TLA-005 (Negative) / ADV-V2-SF-05 Cases A & B: Post-P Escape Trap
    // -------------------------------------------------------------------------

    /**
     * Case A: Starts in P_START (so @Eventually(P) passes!), then enters unfair cycle A <-> B in !P.
     * MUST FAIL with ALWAYS_EVENTUALLY and lasso cycle inside {A, B}.
     */
    @VerifiedWorkflow
    static class AlwaysEventuallyPostPCycleFailSpec {
        @InitialState
        public NodeState initial() {
            return new NodeState(Node.P_START);
        }

        @Action
        public StepResult<NodeState, SfEffect> driftToNonP(NodeState s) {
            return s.phase() == Node.P_START ? StepResult.of(new NodeState(Node.A), "p->a") : StepResult.disabled();
        }

        @Action
        public StepResult<NodeState, SfEffect> aToB(NodeState s) {
            return s.phase() == Node.A ? StepResult.of(new NodeState(Node.B), "a->b") : StepResult.disabled();
        }

        @Action
        public StepResult<NodeState, SfEffect> bToA(NodeState s) {
            return s.phase() == Node.B ? StepResult.of(new NodeState(Node.A), "b->a") : StepResult.disabled();
        }

        @Eventually("eventuallyP")
        public boolean eventuallyP(NodeState s) {
            return s.phase() == Node.P_START;
        }

        @AlwaysEventually("alwaysEventuallyP")
        public boolean alwaysEventuallyP(NodeState s) {
            return s.phase() == Node.P_START;
        }
    }

    /**
     * Case B: Starts in P_START (so @Eventually(P) passes!), then reaches deadlock DEAD in !P.
     * MUST FAIL with ALWAYS_EVENTUALLY.
     */
    @VerifiedWorkflow
    static class AlwaysEventuallyPostPDeadlockFailSpec {
        @InitialState
        public NodeState initial() {
            return new NodeState(Node.P_START);
        }

        @Action
        public StepResult<NodeState, SfEffect> driftToDeadlock(NodeState s) {
            return s.phase() == Node.P_START
                    ? StepResult.of(new NodeState(Node.DEAD), "p->dead")
                    : StepResult.disabled();
        }

        @Eventually("eventuallyP")
        public boolean eventuallyP(NodeState s) {
            return s.phase() == Node.P_START;
        }

        @AlwaysEventually("alwaysEventuallyP")
        public boolean alwaysEventuallyP(NodeState s) {
            return s.phase() == Node.P_START;
        }
    }

    @Test
    void alwaysEventuallyRejectsPostPInfiniteCycleAndDeadlock() {
        // Case A: Post-P infinite cycle in !P
        VerificationReport<NodeState> cycleReport = JavaModelChecker.verify(new AlwaysEventuallyPostPCycleFailSpec());
        assertThat(cycleReport.passed()).isFalse();
        // @Eventually(P) MUST NOT fail because initial state is in P!
        assertThat(cycleReport.violations())
                .noneMatch(v -> v.kind() == Violation.Kind.LIVENESS || v.kind() == Violation.Kind.DEADLOCK);
        assertThat(cycleReport.violations()).hasSize(1);
        Violation vc = cycleReport.violations().get(0);
        assertThat(vc.kind()).isEqualTo(Violation.Kind.ALWAYS_EVENTUALLY);
        assertThat(vc.propertyName()).isEqualTo("alwaysEventuallyP");
        assertThat(vc.prefix()).isNotNull();
        assertThat(vc.cycle()).isNotEmpty();
        Set<Node> cyclePhases = vc.cycle().stream()
                .map(step -> ((NodeState) step.resultingState()).phase())
                .collect(Collectors.toSet());
        assertThat(cyclePhases).isSubsetOf(Set.of(Node.A, Node.B));
        assertThat(cyclePhases).doesNotContain(Node.P_START);

        // Case B: Post-P deadlock in !P
        VerificationReport<NodeState> deadlockReport =
                JavaModelChecker.verify(new AlwaysEventuallyPostPDeadlockFailSpec());
        assertThat(deadlockReport.passed()).isFalse();
        assertThat(deadlockReport.violations())
                .noneMatch(v -> v.kind() == Violation.Kind.LIVENESS || v.kind() == Violation.Kind.DEADLOCK);
        assertThat(deadlockReport.violations()).hasSize(1);
        Violation vd = deadlockReport.violations().get(0);
        assertThat(vd.kind()).isEqualTo(Violation.Kind.ALWAYS_EVENTUALLY);
        assertThat(vd.propertyName()).isEqualTo("alwaysEventuallyP");
        assertThat(vd.prefix()).isNotNull();
        assertThat(vd.prefix().finalState()).isEqualTo(new NodeState(Node.DEAD));
    }

    // -------------------------------------------------------------------------
    // REQ-V2-TLA-006 (Positive) / ADV-V2-SF-06 Case C: @EventuallyAlways passes
    // -------------------------------------------------------------------------

    /** Transient !P drains via WF to absorbing P terminal state. */
    @VerifiedWorkflow
    static class EventuallyAlwaysWfAbsorbingPassSpec {
        @InitialState
        public NodeState initial() {
            return new NodeState(Node.NON_P);
        }

        @Action(fairness = Fairness.WEAK, fairGroup = "settle")
        public StepResult<NodeState, SfEffect> settle(NodeState s) {
            return s.phase() == Node.NON_P
                    ? StepResult.of(new NodeState(Node.P1), "settle")
                    : StepResult.disabled();
        }

        @EventuallyAlways("staysInP")
        public boolean staysInP(NodeState s) {
            return s.phase() == Node.P1;
        }
    }

    /** Transient !P cycle A <-> B (with WF bToA) drains via SF into a fair cycle P1 <-> P2 strictly inside P. */
    @VerifiedWorkflow
    static class EventuallyAlwaysSfCycleInPPassSpec {
        @InitialState
        public NodeState initial() {
            return new NodeState(Node.A);
        }

        @Action
        public StepResult<NodeState, SfEffect> aToB(NodeState s) {
            return s.phase() == Node.A ? StepResult.of(new NodeState(Node.B), "a->b") : StepResult.disabled();
        }

        // WF(bToA) rules out TLA+ implicit stuttering <A, B, B, ...> at B (REQ-V2-TLA-004 & SRS-TVJ-002 Section 5.1)
        @Action(fairness = Fairness.WEAK, fairGroup = "bToA")
        public StepResult<NodeState, SfEffect> bToA(NodeState s) {
            return s.phase() == Node.B ? StepResult.of(new NodeState(Node.A), "b->a") : StepResult.disabled();
        }

        @Action(fairness = Fairness.STRONG, fairGroup = "enterP")
        public StepResult<NodeState, SfEffect> enterP(NodeState s) {
            return s.phase() == Node.A ? StepResult.of(new NodeState(Node.P1), "a->p1") : StepResult.disabled();
        }

        @Action
        public StepResult<NodeState, SfEffect> p1ToP2(NodeState s) {
            return s.phase() == Node.P1 ? StepResult.of(new NodeState(Node.P2), "p1->p2") : StepResult.disabled();
        }

        @Action
        public StepResult<NodeState, SfEffect> p2ToP1(NodeState s) {
            return s.phase() == Node.P2 ? StepResult.of(new NodeState(Node.P1), "p2->p1") : StepResult.disabled();
        }

        @EventuallyAlways("staysInP")
        public boolean staysInP(NodeState s) {
            return s.phase() == Node.P1 || s.phase() == Node.P2;
        }
    }

    @Test
    void eventuallyAlwaysPassesWhenTransientNonPDrainsFairlyToP() {
        VerificationReport<NodeState> wfReport = JavaModelChecker.verify(new EventuallyAlwaysWfAbsorbingPassSpec());
        assertThat(wfReport.passed()).isTrue();
        assertThat(wfReport.violations()).isEmpty();

        VerificationReport<NodeState> sfReport = JavaModelChecker.verify(new EventuallyAlwaysSfCycleInPPassSpec());
        assertThat(sfReport.passed()).isTrue();
        assertThat(sfReport.violations()).isEmpty();

        // Direct LivenessChecker.checkEventuallyAlways verification
        List<Violation> directPass = LivenessChecker.checkEventuallyAlways(
                sfReport.graph(),
                "staysInP",
                s -> s.phase() == Node.P1 || s.phase() == Node.P2,
                Map.of("enterP", Fairness.STRONG, "bToA", Fairness.WEAK));
        assertThat(directPass).isEmpty();
    }

    // -------------------------------------------------------------------------
    // REQ-V2-TLA-006 (Negative) / ADV-V2-SF-06 Cases A & B: Alternation & Multi-SCC Witness
    // -------------------------------------------------------------------------

    /**
     * Case A: Fair cycle alternating P_START <-> NON_P.
     * @AlwaysEventually(P) PASSES, while @EventuallyAlways(P) MUST FAIL with EVENTUALLY_ALWAYS
     * and lasso cycle containing NON_P (!P).
     */
    @VerifiedWorkflow
    static class EventuallyAlwaysAlternatingFailSpec {
        @InitialState
        public NodeState initial() {
            return new NodeState(Node.P_START);
        }

        @Action
        public StepResult<NodeState, SfEffect> toNonP(NodeState s) {
            return s.phase() == Node.P_START
                    ? StepResult.of(new NodeState(Node.NON_P), "p->!p")
                    : StepResult.disabled();
        }

        @Action(fairness = Fairness.WEAK, fairGroup = "backToP")
        public StepResult<NodeState, SfEffect> backToP(NodeState s) {
            return s.phase() == Node.NON_P
                    ? StepResult.of(new NodeState(Node.P_START), "!p->p")
                    : StepResult.disabled();
        }

        @AlwaysEventually("visitsP")
        public boolean visitsP(NodeState s) {
            return s.phase() == Node.P_START;
        }

        @EventuallyAlways("staysInP")
        public boolean staysInP(NodeState s) {
            return s.phase() == Node.P_START;
        }
    }

    /**
     * Case B (Multi-SCC Witness Trap):
     * START_P branches to BOTH:
     *   (1) Absorbing terminal state A_DONE_P in P (a valid fair SCC discovered first!), AND
     *   (2) Infinite fair cycle LOOP_P (in P) <-> LOOP_NON_P (in !P).
     * MUST STILL FAIL with EVENTUALLY_ALWAYS (proves findFairSCC does not abort on first P-only SCC).
     */
    @VerifiedWorkflow
    static class EventuallyAlwaysMultiSccWitnessSpec {
        @InitialState
        public NodeState initial() {
            return new NodeState(Node.START_P);
        }

        @Action(name = "aFinishInP")
        public StepResult<NodeState, SfEffect> aFinishInP(NodeState s) {
            return s.phase() == Node.START_P
                    ? StepResult.of(new NodeState(Node.A_DONE_P), "finish")
                    : StepResult.disabled();
        }

        @Action(name = "bEnterLoop")
        public StepResult<NodeState, SfEffect> bEnterLoop(NodeState s) {
            return s.phase() == Node.START_P
                    ? StepResult.of(new NodeState(Node.LOOP_P), "enterLoop")
                    : StepResult.disabled();
        }

        @Action(name = "cFlipToNonP")
        public StepResult<NodeState, SfEffect> cFlipToNonP(NodeState s) {
            return s.phase() == Node.LOOP_P
                    ? StepResult.of(new NodeState(Node.LOOP_NON_P), "toNonP")
                    : StepResult.disabled();
        }

        @Action(name = "dFlipToP", fairness = Fairness.WEAK, fairGroup = "flipBack")
        public StepResult<NodeState, SfEffect> dFlipToP(NodeState s) {
            return s.phase() == Node.LOOP_NON_P
                    ? StepResult.of(new NodeState(Node.LOOP_P), "toP")
                    : StepResult.disabled();
        }

        @EventuallyAlways("staysInP")
        public boolean staysInP(NodeState s) {
            return s.phase() != Node.LOOP_NON_P;
        }
    }

    @Test
    void eventuallyAlwaysRejectsAlternatingCycleAndMultiSccWitness() {
        // Case A: Alternating P <-> !P cycle
        VerificationReport<NodeState> altReport = JavaModelChecker.verify(new EventuallyAlwaysAlternatingFailSpec());
        assertThat(altReport.passed()).isFalse();
        // @AlwaysEventually(P) MUST PASS on alternating P <-> !P with fair return to P!
        assertThat(altReport.violations()).noneMatch(v -> v.kind() == Violation.Kind.ALWAYS_EVENTUALLY);
        assertThat(altReport.violations()).hasSize(1);
        Violation va = altReport.violations().get(0);
        assertThat(va.kind()).isEqualTo(Violation.Kind.EVENTUALLY_ALWAYS);
        assertThat(va.propertyName()).isEqualTo("staysInP");
        assertThat(va.cycle()).isNotEmpty();
        assertThat(va.cycle())
                .anyMatch(step -> ((NodeState) step.resultingState()).phase() == Node.NON_P);

        // Case B: Multi-SCC graph with BOTH absorbing P terminal AND separate fair cycle visiting !P
        VerificationReport<NodeState> multiSccReport =
                JavaModelChecker.verify(new EventuallyAlwaysMultiSccWitnessSpec());
        assertThat(multiSccReport.passed()).isFalse();
        assertThat(multiSccReport.violations()).hasSize(1);
        Violation vb = multiSccReport.violations().get(0);
        assertThat(vb.kind()).isEqualTo(Violation.Kind.EVENTUALLY_ALWAYS);
        assertThat(vb.propertyName()).isEqualTo("staysInP");
        assertThat(vb.cycle()).isNotEmpty();
        assertThat(vb.cycle())
                .anyMatch(step -> ((NodeState) step.resultingState()).phase() == Node.LOOP_NON_P);
    }

    // -------------------------------------------------------------------------
    // ADV-V2-SF-08: TLA+ Implicit Stuttering Preservation on Singleton SCCs
    // -------------------------------------------------------------------------

    /** Minimal 2-state A(!Q) --unfair--> Q with NO explicit noOp self-loop: @Eventually fails. */
    @VerifiedWorkflow
    static class ImplicitStutteringEventuallySpec {
        @InitialState
        public NodeState initial() {
            return new NodeState(Node.A);
        }

        @Action
        public StepResult<NodeState, SfEffect> advanceUnfairly(NodeState s) {
            return s.phase() == Node.A ? StepResult.of(new NodeState(Node.Q), "a->q") : StepResult.disabled();
        }

        @Eventually("evQ")
        public boolean evQ(NodeState s) {
            return s.phase() == Node.Q;
        }
    }

    /** Minimal 2-state A(!Q) --unfair--> Q with NO explicit noOp self-loop: @AlwaysEventually fails. */
    @VerifiedWorkflow
    static class ImplicitStutteringAlwaysEventuallySpec {
        @InitialState
        public NodeState initial() {
            return new NodeState(Node.A);
        }

        @Action
        public StepResult<NodeState, SfEffect> advanceUnfairly(NodeState s) {
            return s.phase() == Node.A ? StepResult.of(new NodeState(Node.Q), "a->q") : StepResult.disabled();
        }

        @AlwaysEventually("aeQ")
        public boolean aeQ(NodeState s) {
            return s.phase() == Node.Q;
        }
    }

    /** Minimal 2-state A(!Q) --unfair--> Q with NO explicit noOp self-loop: @EventuallyAlways fails. */
    @VerifiedWorkflow
    static class ImplicitStutteringEventuallyAlwaysSpec {
        @InitialState
        public NodeState initial() {
            return new NodeState(Node.A);
        }

        @Action
        public StepResult<NodeState, SfEffect> advanceUnfairly(NodeState s) {
            return s.phase() == Node.A ? StepResult.of(new NodeState(Node.Q), "a->q") : StepResult.disabled();
        }

        @EventuallyAlways("eaQ")
        public boolean eaQ(NodeState s) {
            return s.phase() == Node.Q;
        }
    }

    @Test
    void preservesTlaImplicitStutteringOnSingletonSccs() {
        VerificationReport<NodeState> evReport = JavaModelChecker.verify(new ImplicitStutteringEventuallySpec());
        assertThat(evReport.passed()).isFalse();
        assertThat(evReport.violations()).hasSize(1);
        assertThat(evReport.violations().get(0).kind()).isEqualTo(Violation.Kind.LIVENESS);
        assertThat(evReport.violations().get(0).propertyName()).isEqualTo("evQ");

        VerificationReport<NodeState> aeReport = JavaModelChecker.verify(new ImplicitStutteringAlwaysEventuallySpec());
        assertThat(aeReport.passed()).isFalse();
        assertThat(aeReport.violations()).hasSize(1);
        assertThat(aeReport.violations().get(0).kind()).isEqualTo(Violation.Kind.ALWAYS_EVENTUALLY);
        assertThat(aeReport.violations().get(0).propertyName()).isEqualTo("aeQ");

        VerificationReport<NodeState> eaReport = JavaModelChecker.verify(new ImplicitStutteringEventuallyAlwaysSpec());
        assertThat(eaReport.passed()).isFalse();
        assertThat(eaReport.violations()).hasSize(1);
        assertThat(eaReport.violations().get(0).kind()).isEqualTo(Violation.Kind.EVENTUALLY_ALWAYS);
        assertThat(eaReport.violations().get(0).propertyName()).isEqualTo("eaQ");
    }
}
