package io.verity4j.core;

import static org.assertj.core.api.Assertions.assertThat;

import io.verity4j.core.annotation.Action;
import io.verity4j.core.annotation.Eventually;
import io.verity4j.core.annotation.Fairness;
import io.verity4j.core.annotation.InitialState;
import io.verity4j.core.annotation.Symmetric;
import io.verity4j.core.annotation.VerifiedWorkflow;
import io.verity4j.core.effect.Effect;
import io.verity4j.core.effect.StepResult;
import io.verity4j.core.engine.JavaModelChecker;
import io.verity4j.core.engine.SymmetryCanonicalizer;
import io.verity4j.core.engine.TraceStep;
import io.verity4j.core.engine.VerificationReport;
import io.verity4j.core.engine.Violation;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/**
 * Track A Phase A2 hardening tests verifying:
 * - P2-1: Guaranteed-fair lasso witness construction in LivenessChecker.buildCycle
 * - P2-2: Symmetry-invariant heuristic canonicalization for groups exceeding 7!
 */
class TrackAHardeningTest {

    // -------------------------------------------------------------------------
    // P2-1: Guaranteed-fair lasso witness inside SCC with shorter unfair sub-cycle
    // -------------------------------------------------------------------------

    enum LassoNode {
        A,
        B,
        C,
        GOAL
    }

    record LassoState(LassoNode node) {}

    /**
     * SCC {A, B, C}:
     *   - Short cycle A <-> B (length 2) where SF(g) is enabled at A and B (A->GOAL, B->GOAL)
     *     but NOT fulfilled inside A <-> B!
     *   - Longer cycle A -> B -> C -> A where B -> C fulfills SF(g) inside the SCC.
     * The SCC {A, B, C} IS genuinely fair, so @Eventually(GOAL) fails — and the reported
     * lasso cycle MUST traverse B -> C (fulfilling SF(g)) and close back to the anchor.
     */
    @VerifiedWorkflow(name = "FairLassoWitnessSf")
    static final class FairLassoWitnessSfSpec {

        @InitialState
        public LassoState initial() {
            return new LassoState(LassoNode.A);
        }

        @Action
        public StepResult<LassoState, Effect> aToB(LassoState s) {
            return s.node() == LassoNode.A
                    ? StepResult.of(new LassoState(LassoNode.B), "A->B")
                    : StepResult.disabled();
        }

        @Action
        public StepResult<LassoState, Effect> bToA(LassoState s) {
            return s.node() == LassoNode.B
                    ? StepResult.of(new LassoState(LassoNode.A), "B->A (short unfair sub-cycle)")
                    : StepResult.disabled();
        }

        @Action(fairness = Fairness.STRONG, fairGroup = "sfGroup")
        public StepResult<LassoState, Effect> bToCInternalSf(LassoState s) {
            return s.node() == LassoNode.B
                    ? StepResult.of(new LassoState(LassoNode.C), "B->C fulfills sfGroup inside SCC")
                    : StepResult.disabled();
        }

        @Action
        public StepResult<LassoState, Effect> cToA(LassoState s) {
            return s.node() == LassoNode.C
                    ? StepResult.of(new LassoState(LassoNode.A), "C->A")
                    : StepResult.disabled();
        }

        @Action(fairness = Fairness.STRONG, fairGroup = "sfGroup")
        public StepResult<LassoState, Effect> escapeToGoal(LassoState s) {
            return (s.node() == LassoNode.A || s.node() == LassoNode.B)
                    ? StepResult.of(new LassoState(LassoNode.GOAL), "escape to GOAL")
                    : StepResult.disabled();
        }

        @Eventually("reachesGoal")
        public boolean reachesGoal(LassoState s) {
            return s.node() == LassoNode.GOAL;
        }
    }

    /**
     * SCC {A, B, C} with WF(wfEscape) enabled at A and B (A->GOAL, B->GOAL) and disabled ONLY at C.
     * Short cycle A <-> B violates WF(wfEscape); valid fair witness MUST visit C and return to anchor.
     */
    @VerifiedWorkflow(name = "FairLassoWitnessWf")
    static final class FairLassoWitnessWfSpec {

        @InitialState
        public LassoState initial() {
            return new LassoState(LassoNode.A);
        }

        @Action
        public StepResult<LassoState, Effect> aToB(LassoState s) {
            return s.node() == LassoNode.A
                    ? StepResult.of(new LassoState(LassoNode.B), "A->B")
                    : StepResult.disabled();
        }

        @Action
        public StepResult<LassoState, Effect> bToA(LassoState s) {
            return s.node() == LassoNode.B
                    ? StepResult.of(new LassoState(LassoNode.A), "B->A")
                    : StepResult.disabled();
        }

        @Action
        public StepResult<LassoState, Effect> bToC(LassoState s) {
            return s.node() == LassoNode.B
                    ? StepResult.of(new LassoState(LassoNode.C), "B->C disables wfEscape")
                    : StepResult.disabled();
        }

        @Action
        public StepResult<LassoState, Effect> cToA(LassoState s) {
            return s.node() == LassoNode.C
                    ? StepResult.of(new LassoState(LassoNode.A), "C->A")
                    : StepResult.disabled();
        }

        @Action(fairness = Fairness.WEAK, fairGroup = "wfEscape")
        public StepResult<LassoState, Effect> wfEscape(LassoState s) {
            return (s.node() == LassoNode.A || s.node() == LassoNode.B)
                    ? StepResult.of(new LassoState(LassoNode.GOAL), "WF escape")
                    : StepResult.disabled();
        }

        @Eventually("reachesGoal")
        public boolean reachesGoal(LassoState s) {
            return s.node() == LassoNode.GOAL;
        }
    }

    @Test
    void livenessLassoCycleIncludesStrongFairnessFulfillingEdgeAndClosesAtAnchor() {
        VerificationReport<LassoState> report = JavaModelChecker.verify(new FairLassoWitnessSfSpec());
        assertThat(report.passed()).isFalse();
        assertThat(report.violations()).hasSize(1);

        Violation v = report.violations().get(0);
        assertThat(v.kind()).isEqualTo(Violation.Kind.LIVENESS);
        List<TraceStep<?>> cycle = v.cycle();
        assertThat(cycle).isNotEmpty();

        Object anchorState = v.prefix().finalState();
        assertThat(cycle.get(cycle.size() - 1).resultingState())
                .as("Fair lasso cycle must close back at anchor state")
                .isEqualTo(anchorState);
        assertThat(cycle.stream().map(TraceStep::actionName))
                .as("Fair lasso witness must traverse the SF-fulfilling internal edge bToCInternalSf")
                .contains("bToCInternalSf");
    }

    @Test
    void livenessLassoCycleVisitsWeakFairnessDisablingStateAndClosesAtAnchor() {
        VerificationReport<LassoState> report = JavaModelChecker.verify(new FairLassoWitnessWfSpec());
        assertThat(report.passed()).isFalse();
        assertThat(report.violations()).hasSize(1);

        Violation v = report.violations().get(0);
        assertThat(v.kind()).isEqualTo(Violation.Kind.LIVENESS);
        List<TraceStep<?>> cycle = v.cycle();
        assertThat(cycle).isNotEmpty();

        Object anchorState = v.prefix().finalState();
        assertThat(cycle.get(cycle.size() - 1).resultingState())
                .as("Fair lasso cycle must close back at anchor state")
                .isEqualTo(anchorState);
        assertThat(cycle.stream().map(s -> (Object) s.resultingState()).toList())
                .as("Fair lasso witness must visit disabling node C where wfEscape is disabled")
                .contains(new LassoState(LassoNode.C));
    }

    // -------------------------------------------------------------------------
    // P2-2: Symmetry-invariant heuristic canonicalization for > 7! permutations
    // -------------------------------------------------------------------------

    enum Actor8 {
        @Symmetric(group = "workers") A1,
        @Symmetric(group = "workers") A2,
        @Symmetric(group = "workers") A3,
        @Symmetric(group = "workers") A4,
        @Symmetric(group = "workers") A5,
        @Symmetric(group = "workers") A6,
        @Symmetric(group = "workers") A7,
        @Symmetric(group = "workers") A8
    }

    record ActorScoreState(Map<Actor8, Integer> scores) {}

    @Test
    void symmetryHeuristicAboveSevenFactorialCanonicalizesKeyedMapsInvariantly() {
        SymmetryCanonicalizer<ActorScoreState> canonicalizer =
                SymmetryCanonicalizer.forStateClass(ActorScoreState.class);
        assertThat(canonicalizer.hasSymmetry()).isTrue();

        ActorScoreState s1 = new ActorScoreState(Map.of(Actor8.A6, 10, Actor8.A8, 5));
        ActorScoreState s2 = new ActorScoreState(Map.of(Actor8.A2, 5, Actor8.A5, 10));

        ActorScoreState c1 = canonicalizer.canonicalize(s1);
        ActorScoreState c2 = canonicalizer.canonicalize(s2);

        assertThat(c1)
                .as("Symmetric keyed maps under >7! group must canonicalize to the same representative")
                .isEqualTo(c2);
        assertThat(c1.scores().keySet()).containsExactlyInAnyOrder(Actor8.A1, Actor8.A2);
        assertThat(c1.scores().values()).containsExactlyInAnyOrder(5, 10);
    }
}
