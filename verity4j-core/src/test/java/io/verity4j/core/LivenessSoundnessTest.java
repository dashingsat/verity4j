package io.verity4j.core;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.verity4j.core.annotation.Action;
import io.verity4j.core.annotation.Eventually;
import io.verity4j.core.annotation.Fairness;
import io.verity4j.core.annotation.InitialState;
import io.verity4j.core.annotation.LeadsTo;
import io.verity4j.core.annotation.StatePredicate;
import io.verity4j.core.annotation.VerifiedWorkflow;
import io.verity4j.core.effect.Effect;
import io.verity4j.core.effect.StepResult;
import io.verity4j.core.engine.JavaModelChecker;
import io.verity4j.core.engine.TraceStep;
import io.verity4j.core.engine.VerificationOptions;
import io.verity4j.core.engine.VerificationReport;
import io.verity4j.core.engine.Violation;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;

/**
 * Soundness verification suite for REQ-LIVE-001 through REQ-LIVE-005
 * and all 8 Tarjan SCC / weak-fairness traps ADV-LIVE-01 through ADV-LIVE-08.
 */
class LivenessSoundnessTest {

    sealed interface LiveEffect extends Effect {
        record Tick() implements LiveEffect {}
    }

    enum Node {
        V0,
        A,
        B,
        Q,
        W,
        STUCK,
        IN_P,
        LOOP_A,
        LOOP_B,
        DONE,
        PENDING,
        ESCALATED,
        EXECUTING,
        RECONCILING,
        FAILED
    }

    record NodeState(Node phase) {}

    // -------------------------------------------------------------------------
    // REQ-LIVE-001: Deadlock Detection (Positive + Negative + ADV-LIVE-05/06)
    // -------------------------------------------------------------------------

    @VerifiedWorkflow
    static class CleanTerminatingSpec {
        @InitialState
        public NodeState initial() {
            return new NodeState(Node.V0);
        }

        @Action(fairness = Fairness.WEAK)
        public StepResult<NodeState, LiveEffect> finish(NodeState s) {
            return s.phase() == Node.V0
                    ? StepResult.of(new NodeState(Node.DONE), "done")
                    : StepResult.disabled();
        }

        @Eventually("reachesDone")
        public boolean reachesDone(NodeState s) {
            return s.phase() == Node.DONE;
        }
    }

    @Test
    void noDeadlockWhenTerminalSatisfiesEventually() {
        VerificationReport<NodeState> report = JavaModelChecker.verify(new CleanTerminatingSpec());

        assertThat(report.passed()).isTrue();
        assertThat(report.violations()).isEmpty();
    }

    @VerifiedWorkflow
    static class ZeroOutgoingDeadlockSpec {
        @InitialState
        public NodeState initial() {
            return new NodeState(Node.V0);
        }

        @Action(fairness = Fairness.WEAK)
        public StepResult<NodeState, LiveEffect> toStuck(NodeState s) {
            return s.phase() == Node.V0
                    ? StepResult.of(new NodeState(Node.STUCK), "stuck")
                    : StepResult.disabled();
        }

        @Action(fairness = Fairness.WEAK)
        public StepResult<NodeState, LiveEffect> toDone(NodeState s) {
            return s.phase() == Node.V0
                    ? StepResult.of(new NodeState(Node.DONE), "done")
                    : StepResult.disabled();
        }

        @Eventually("reachesDone")
        public boolean reachesDone(NodeState s) {
            return s.phase() == Node.DONE;
        }
    }

    /** ADV-LIVE-05: Singleton stuttering self-loop with NO non-stuttering exit -> DEADLOCK. */
    @VerifiedWorkflow
    static class PureStallSelfLoopSpec {
        @InitialState
        public NodeState initial() {
            return new NodeState(Node.A);
        }

        @Action(fairness = Fairness.WEAK)
        public StepResult<NodeState, LiveEffect> stutterOnly(NodeState s) {
            return StepResult.noOp(s, "stutter");
        }

        @Eventually("reachesQ")
        public boolean reachesQ(NodeState s) {
            return s.phase() == Node.Q;
        }
    }

    /** ADV-LIVE-06: Post-Q deadlock (v0 -fair-> Q -unfair-> W with 0 outgoing edges) MUST PASS. */
    @VerifiedWorkflow
    static class PostQDeadlockSpec {
        @InitialState
        public NodeState initial() {
            return new NodeState(Node.V0);
        }

        @Action(fairness = Fairness.WEAK)
        public StepResult<NodeState, LiveEffect> reachQ(NodeState s) {
            return s.phase() == Node.V0
                    ? StepResult.of(new NodeState(Node.Q), "toQ")
                    : StepResult.disabled();
        }

        @Action(fairness = Fairness.NONE)
        public StepResult<NodeState, LiveEffect> driftPastQToDeadlock(NodeState s) {
            return s.phase() == Node.Q
                    ? StepResult.of(new NodeState(Node.W), "pastQ")
                    : StepResult.disabled();
        }

        @Eventually("reachesQ")
        public boolean reachesQ(NodeState s) {
            return s.phase() == Node.Q;
        }
    }

    @Test
    void catchesDeadlockInEventually() {
        // (a) 0 outgoing edges in !Q -> DEADLOCK with shortest BFS prefix to STUCK
        VerificationReport<NodeState> zeroOut = JavaModelChecker.verify(new ZeroOutgoingDeadlockSpec());
        assertThat(zeroOut.passed()).isFalse();
        Violation deadlock = zeroOut.violations().stream()
                .filter(v -> v.kind() == Violation.Kind.DEADLOCK)
                .findFirst()
                .orElseThrow();
        assertThat(deadlock.prefix().steps()).hasSize(1);
        assertThat(deadlock.prefix().finalState()).isEqualTo(new NodeState(Node.STUCK));

        // (b) ADV-LIVE-05: Only stuttering self-loop in !Q -> DEADLOCK (not LIVENESS)
        VerificationReport<NodeState> pureStall = JavaModelChecker.verify(new PureStallSelfLoopSpec());
        assertThat(pureStall.passed()).isFalse();
        assertThat(pureStall.violations()).anyMatch(v -> v.kind() == Violation.Kind.DEADLOCK);
        assertThat(pureStall.violations()).noneMatch(v -> v.kind() == Violation.Kind.LIVENESS);

        // (c) ADV-LIVE-06: Post-Q deadlock must NOT cause false positive
        VerificationReport<NodeState> postQ = JavaModelChecker.verify(new PostQDeadlockSpec());
        assertThat(postQ.passed()).isTrue();
        assertThat(postQ.violations()).isEmpty();
    }

    // -------------------------------------------------------------------------
    // REQ-LIVE-002 Positive & ADV-LIVE-03: Weak Fairness Escape
    // -------------------------------------------------------------------------

    /** ADV-LIVE-03a: Singleton stuttering (unfair noOp) + fair escape to Q -> PASS. */
    @VerifiedWorkflow
    static class SingletonStutterUnfairWithFairEscapeSpec {
        @InitialState
        public NodeState initial() {
            return new NodeState(Node.A);
        }

        @Action(fairness = Fairness.NONE)
        public StepResult<NodeState, LiveEffect> unfairNoOp(NodeState s) {
            return s.phase() == Node.A ? StepResult.noOp(s, "stutter") : StepResult.disabled();
        }

        @Action(fairness = Fairness.WEAK, fairGroup = "escape")
        public StepResult<NodeState, LiveEffect> fairEscape(NodeState s) {
            return s.phase() == Node.A ? StepResult.of(new NodeState(Node.Q), "escape") : StepResult.disabled();
        }

        @Eventually("reachesQ")
        public boolean reachesQ(NodeState s) {
            return s.phase() == Node.Q;
        }
    }

    /** ADV-LIVE-03b: Singleton stuttering (fair noOp in SAME group!) + fair escape to Q -> PASS. */
    @VerifiedWorkflow
    static class SingletonStutterFairSameGroupWithFairEscapeSpec {
        @InitialState
        public NodeState initial() {
            return new NodeState(Node.A);
        }

        @Action(fairness = Fairness.WEAK, fairGroup = "escape")
        public StepResult<NodeState, LiveEffect> fairNoOp(NodeState s) {
            return s.phase() == Node.A ? StepResult.noOp(s, "sameGroupStutter") : StepResult.disabled();
        }

        @Action(fairness = Fairness.WEAK, fairGroup = "escape")
        public StepResult<NodeState, LiveEffect> fairEscape(NodeState s) {
            return s.phase() == Node.A ? StepResult.of(new NodeState(Node.Q), "escape") : StepResult.disabled();
        }

        @Eventually("reachesQ")
        public boolean reachesQ(NodeState s) {
            return s.phase() == Node.Q;
        }
    }

    /** Multi-node unfair cycle A <-> B where fair escape is enabled at BOTH A and B -> PASS. */
    @VerifiedWorkflow
    static class MultiNodeCycleWithFullFairEscapeSpec {
        @InitialState
        public NodeState initial() {
            return new NodeState(Node.A);
        }

        @Action(fairness = Fairness.NONE)
        public StepResult<NodeState, LiveEffect> toggle(NodeState s) {
            if (s.phase() == Node.A) {
                return StepResult.of(new NodeState(Node.B), "A->B");
            }
            if (s.phase() == Node.B) {
                return StepResult.of(new NodeState(Node.A), "B->A");
            }
            return StepResult.disabled();
        }

        @Action(fairness = Fairness.WEAK, fairGroup = "escape")
        public StepResult<NodeState, LiveEffect> fairEscape(NodeState s) {
            if (s.phase() == Node.A || s.phase() == Node.B) {
                return StepResult.of(new NodeState(Node.Q), "escape");
            }
            return StepResult.disabled();
        }

        @Eventually("reachesQ")
        public boolean reachesQ(NodeState s) {
            return s.phase() == Node.Q;
        }
    }

    @Test
    void passesWeakFairnessEscapeFromSingleAndMultiNodeSccs() {
        VerificationReport<NodeState> unfairNoOp =
                JavaModelChecker.verify(new SingletonStutterUnfairWithFairEscapeSpec());
        assertThat(unfairNoOp.passed()).isTrue();
        assertThat(unfairNoOp.violations()).isEmpty();

        VerificationReport<NodeState> fairNoOp =
                JavaModelChecker.verify(new SingletonStutterFairSameGroupWithFairEscapeSpec());
        assertThat(fairNoOp.passed()).isTrue();
        assertThat(fairNoOp.violations()).isEmpty();

        VerificationReport<NodeState> multiNode =
                JavaModelChecker.verify(new MultiNodeCycleWithFullFairEscapeSpec());
        assertThat(multiNode.passed()).isTrue();
        assertThat(multiNode.violations()).isEmpty();
    }

    // -------------------------------------------------------------------------
    // REQ-LIVE-002 Negative & ADV-LIVE-01, ADV-LIVE-02, ADV-LIVE-04
    // -------------------------------------------------------------------------

    /** ADV-LIVE-01: Partial enablement (exists vs forall) in multi-node SCC A <-> B -> LIVENESS FAIL. */
    @VerifiedWorkflow
    static class PartialEnablementTrapSpec {
        @InitialState
        public NodeState initial() {
            return new NodeState(Node.A);
        }

        @Action(fairness = Fairness.NONE)
        public StepResult<NodeState, LiveEffect> toggle(NodeState s) {
            if (s.phase() == Node.A) {
                return StepResult.of(new NodeState(Node.B), "A->B");
            }
            if (s.phase() == Node.B) {
                return StepResult.of(new NodeState(Node.A), "B->A");
            }
            return StepResult.disabled();
        }

        @Action(fairness = Fairness.WEAK)
        public StepResult<NodeState, LiveEffect> onlyEnabledAtA(NodeState s) {
            if (s.phase() == Node.A) {
                return StepResult.of(new NodeState(Node.Q), "A->Q");
            }
            return StepResult.disabled();
        }

        @Eventually("reachesQ")
        public boolean reachesQ(NodeState s) {
            return s.phase() == Node.Q;
        }
    }

    /** ADV-LIVE-02: Fair group G fulfilled inside SCC (A -G-> B, B -unfair-> A, B -G-> Q) -> LIVENESS FAIL. */
    @VerifiedWorkflow
    static class FulfilledInsideSccTrapSpec {
        @InitialState
        public NodeState initial() {
            return new NodeState(Node.A);
        }

        @Action(fairness = Fairness.WEAK, fairGroup = "G")
        public StepResult<NodeState, LiveEffect> gStep(NodeState s) {
            if (s.phase() == Node.A) {
                return StepResult.of(new NodeState(Node.B), "A-G->B");
            }
            if (s.phase() == Node.B) {
                return StepResult.of(new NodeState(Node.Q), "B-G->Q");
            }
            return StepResult.disabled();
        }

        @Action(fairness = Fairness.NONE)
        public StepResult<NodeState, LiveEffect> backToA(NodeState s) {
            if (s.phase() == Node.B) {
                return StepResult.of(new NodeState(Node.A), "B->A");
            }
            return StepResult.disabled();
        }

        @Eventually("reachesQ")
        public boolean reachesQ(NodeState s) {
            return s.phase() == Node.Q;
        }
    }

    /** ADV-LIVE-04: Singleton stuttering self-loop with ONLY unfair exit to Q -> LIVENESS FAIL (NOT DEADLOCK). */
    @VerifiedWorkflow
    static class SingletonStutterUnfairExitSpec {
        @InitialState
        public NodeState initial() {
            return new NodeState(Node.A);
        }

        @Action(fairness = Fairness.NONE)
        public StepResult<NodeState, LiveEffect> stutter(NodeState s) {
            return s.phase() == Node.A ? StepResult.noOp(s, "stutter") : StepResult.disabled();
        }

        @Action(fairness = Fairness.NONE)
        public StepResult<NodeState, LiveEffect> unfairExit(NodeState s) {
            return s.phase() == Node.A ? StepResult.of(new NodeState(Node.Q), "unfairExit") : StepResult.disabled();
        }

        @Eventually("reachesQ")
        public boolean reachesQ(NodeState s) {
            return s.phase() == Node.Q;
        }
    }

    @Test
    void catchesAllWeakFairnessSoundnessTraps() {
        // ADV-LIVE-01: Partial enablement (enabled at A, disabled at B)
        VerificationReport<NodeState> partial = JavaModelChecker.verify(new PartialEnablementTrapSpec());
        assertThat(partial.passed()).isFalse();
        Violation partialVio = partial.violations().stream()
                .filter(v -> v.kind() == Violation.Kind.LIVENESS)
                .findFirst()
                .orElseThrow();
        assertThat(partialVio.prefix()).isNotNull();
        assertThat(partialVio.cycle()).isNotEmpty();
        Set<Object> cycleStates = new HashSet<>();
        for (TraceStep<?> step : partialVio.cycle()) {
            cycleStates.add(step.resultingState());
        }
        assertThat(cycleStates).contains(new NodeState(Node.A), new NodeState(Node.B));

        // Disabling checkLiveness skips liveness checks
        VerificationReport<NodeState> livenessSkipped = JavaModelChecker.verify(
                new PartialEnablementTrapSpec(), new VerificationOptions(100, true, false));
        assertThat(livenessSkipped.passed()).isTrue();

        // ADV-LIVE-02: Fair group fulfilled inside SCC
        VerificationReport<NodeState> fulfilled = JavaModelChecker.verify(new FulfilledInsideSccTrapSpec());
        assertThat(fulfilled.passed()).isFalse();
        Violation fulfilledVio = fulfilled.violations().stream()
                .filter(v -> v.kind() == Violation.Kind.LIVENESS)
                .findFirst()
                .orElseThrow();
        assertThat(fulfilledVio.cycle()).isNotEmpty();

        // ADV-LIVE-04: Singleton stuttering self-loop with ONLY unfair exit -> LIVENESS (NOT DEADLOCK)
        VerificationReport<NodeState> unfairExit = JavaModelChecker.verify(new SingletonStutterUnfairExitSpec());
        assertThat(unfairExit.passed()).isFalse();
        assertThat(unfairExit.violations()).anyMatch(v -> v.kind() == Violation.Kind.LIVENESS);
        assertThat(unfairExit.violations()).noneMatch(v -> v.kind() == Violation.Kind.DEADLOCK);
        Violation unfairExitVio = unfairExit.violations().stream()
                .filter(v -> v.kind() == Violation.Kind.LIVENESS)
                .findFirst()
                .orElseThrow();
        assertThat(unfairExitVio.cycle()).isNotEmpty();
    }

    // -------------------------------------------------------------------------
    // REQ-LIVE-004 & ADV-LIVE-07: Grouped Nondeterministic Weak Fairness
    // -------------------------------------------------------------------------

    /** ADV-LIVE-07 Positive: Two fair actions in group "exec" collectively cover A -> Q and B -> Q -> PASS. */
    @VerifiedWorkflow
    static class GroupedFairnessCollectiveEscapeSpec {
        @InitialState
        public NodeState initial() {
            return new NodeState(Node.A);
        }

        @Action(fairness = Fairness.NONE)
        public StepResult<NodeState, LiveEffect> flip(NodeState s) {
            if (s.phase() == Node.A) {
                return StepResult.of(new NodeState(Node.B), "A->B");
            }
            if (s.phase() == Node.B) {
                return StepResult.of(new NodeState(Node.A), "B->A");
            }
            return StepResult.disabled();
        }

        @Action(fairness = Fairness.WEAK, fairGroup = "exec")
        public StepResult<NodeState, LiveEffect> execOk(NodeState s) {
            return s.phase() == Node.A ? StepResult.of(new NodeState(Node.Q), "ok") : StepResult.disabled();
        }

        @Action(fairness = Fairness.WEAK, fairGroup = "exec")
        public StepResult<NodeState, LiveEffect> execFail(NodeState s) {
            return s.phase() == Node.B ? StepResult.of(new NodeState(Node.Q), "fail") : StepResult.disabled();
        }

        @Eventually("reachesQ")
        public boolean reachesQ(NodeState s) {
            return s.phase() == Node.Q;
        }
    }

    /** Nondeterministic activity outcomes in shared fairGroup "exec" -> PASS. */
    @VerifiedWorkflow
    static class NondeterministicActivityGroupSpec {
        @InitialState
        public NodeState initial() {
            return new NodeState(Node.EXECUTING);
        }

        @Action(fairness = Fairness.NONE)
        public StepResult<NodeState, LiveEffect> duplicateSignal(NodeState s) {
            return s.phase() == Node.EXECUTING ? StepResult.noOp(s, "dup") : StepResult.disabled();
        }

        @Action(fairness = Fairness.WEAK, fairGroup = "exec")
        public StepResult<NodeState, LiveEffect> execSucceed(NodeState s) {
            return s.phase() == Node.EXECUTING
                    ? StepResult.of(new NodeState(Node.DONE), "succeeded")
                    : StepResult.disabled();
        }

        @Action(fairness = Fairness.WEAK, fairGroup = "exec")
        public StepResult<NodeState, LiveEffect> execFail(NodeState s) {
            return s.phase() == Node.EXECUTING
                    ? StepResult.of(new NodeState(Node.FAILED), "failed")
                    : StepResult.disabled();
        }

        @Action(fairness = Fairness.WEAK, fairGroup = "exec")
        public StepResult<NodeState, LiveEffect> execTimeout(NodeState s) {
            return s.phase() == Node.EXECUTING
                    ? StepResult.of(new NodeState(Node.RECONCILING), "timeout")
                    : StepResult.disabled();
        }

        @Action(fairness = Fairness.WEAK)
        public StepResult<NodeState, LiveEffect> probeFinish(NodeState s) {
            return s.phase() == Node.RECONCILING
                    ? StepResult.of(new NodeState(Node.DONE), "probed")
                    : StepResult.disabled();
        }

        @Eventually("terminates")
        public boolean terminates(NodeState s) {
            return s.phase() == Node.DONE || s.phase() == Node.FAILED;
        }
    }

    @Test
    void handlesGroupedFairnessActions() {
        VerificationReport<NodeState> collective =
                JavaModelChecker.verify(new GroupedFairnessCollectiveEscapeSpec());
        assertThat(collective.passed()).isTrue();
        assertThat(collective.violations()).isEmpty();

        VerificationReport<NodeState> nondet =
                JavaModelChecker.verify(new NondeterministicActivityGroupSpec());
        assertThat(nondet.passed()).isTrue();
        assertThat(nondet.violations()).isEmpty();
    }

    /** ADV-LIVE-07 Negative: Group "g" has g_exit (A->Q, B->Q) AND g_spin (A->B inside SCC) -> LIVENESS FAIL. */
    @VerifiedWorkflow
    static class GroupedFairnessPartialEscapeTrapSpec {
        @InitialState
        public NodeState initial() {
            return new NodeState(Node.A);
        }

        @Action(fairness = Fairness.WEAK, fairGroup = "g")
        public StepResult<NodeState, LiveEffect> gExit(NodeState s) {
            if (s.phase() == Node.A || s.phase() == Node.B) {
                return StepResult.of(new NodeState(Node.Q), "gExit");
            }
            return StepResult.disabled();
        }

        @Action(fairness = Fairness.WEAK, fairGroup = "g")
        public StepResult<NodeState, LiveEffect> gSpin(NodeState s) {
            if (s.phase() == Node.A) {
                return StepResult.of(new NodeState(Node.B), "gSpin");
            }
            return StepResult.disabled();
        }

        @Action(fairness = Fairness.NONE)
        public StepResult<NodeState, LiveEffect> unfairBack(NodeState s) {
            if (s.phase() == Node.B) {
                return StepResult.of(new NodeState(Node.A), "back");
            }
            return StepResult.disabled();
        }

        @Eventually("reachesQ")
        public boolean reachesQ(NodeState s) {
            return s.phase() == Node.Q;
        }
    }

    @Test
    void failsGroupedFairnessWhenOneGroupActionStaysInsideScc() {
        VerificationReport<NodeState> report =
                JavaModelChecker.verify(new GroupedFairnessPartialEscapeTrapSpec());

        assertThat(report.passed()).isFalse();
        Violation vio = report.violations().stream()
                .filter(v -> v.kind() == Violation.Kind.LIVENESS)
                .findFirst()
                .orElseThrow();
        assertThat(vio.cycle()).isNotEmpty();
    }

    // -------------------------------------------------------------------------
    // REQ-LIVE-003 & ADV-LIVE-08: @LeadsTo(P, Q) Four-Way Boundary Matrix
    // -------------------------------------------------------------------------

    /** Valid P ~> Q where P && !Q escapes fairly to Q. */
    @VerifiedWorkflow
    @LeadsTo(from = "inP", to = "inQ", description = "P leads to Q")
    static class ValidLeadsToSpec {
        @InitialState
        public NodeState initial() {
            return new NodeState(Node.V0);
        }

        @Action(fairness = Fairness.NONE)
        public StepResult<NodeState, LiveEffect> enterP(NodeState s) {
            if (s.phase() == Node.V0) {
                return StepResult.of(new NodeState(Node.IN_P), "enterP");
            }
            if (s.phase() == Node.IN_P) {
                return StepResult.noOp(s, "stutterInP");
            }
            return StepResult.disabled();
        }

        @Action(fairness = Fairness.WEAK)
        public StepResult<NodeState, LiveEffect> settleQ(NodeState s) {
            return s.phase() == Node.IN_P
                    ? StepResult.of(new NodeState(Node.Q), "settleQ")
                    : StepResult.disabled();
        }

        @StatePredicate("inP")
        public boolean inP(NodeState s) {
            return s.phase() == Node.IN_P;
        }

        @StatePredicate("inQ")
        public boolean inQ(NodeState s) {
            return s.phase() == Node.Q;
        }
    }

    /** ADV-LIVE-08(a): P is unreachable -> vacuous PASS. */
    @VerifiedWorkflow
    @LeadsTo(from = "unreachableP", to = "inQ")
    static class UnreachablePLeadsToSpec {
        @InitialState
        public NodeState initial() {
            return new NodeState(Node.V0);
        }

        @Action(fairness = Fairness.NONE)
        public StepResult<NodeState, LiveEffect> spin(NodeState s) {
            return StepResult.noOp(s, "spin");
        }

        @StatePredicate("unreachableP")
        public boolean unreachableP(NodeState s) {
            return s.phase() == Node.IN_P;
        }

        @StatePredicate("inQ")
        public boolean inQ(NodeState s) {
            return s.phase() == Node.Q;
        }
    }

    /** ADV-LIVE-08(b): P => Q everywhere (S_0 = empty) -> PASS. */
    @VerifiedWorkflow
    @LeadsTo(from = "pImpliesQ", to = "inQ")
    static class PImpliesQLeadsToSpec {
        @InitialState
        public NodeState initial() {
            return new NodeState(Node.V0);
        }

        @Action(fairness = Fairness.NONE)
        public StepResult<NodeState, LiveEffect> spinOrGoQ(NodeState s) {
            if (s.phase() == Node.V0) {
                return StepResult.of(new NodeState(Node.Q), "toQ");
            }
            return StepResult.noOp(s, "stay");
        }

        @StatePredicate("pImpliesQ")
        public boolean pImpliesQ(NodeState s) {
            return s.phase() == Node.Q;
        }

        @StatePredicate("inQ")
        public boolean inQ(NodeState s) {
            return s.phase() == Node.Q;
        }
    }

    /** ADV-LIVE-08(d): Unfair loop in !Q reachable from v0, NOT reachable from P && !Q -> PASS. */
    @VerifiedWorkflow
    @LeadsTo(from = "inP", to = "inQ")
    static class UnrelatedUnfairLoopLeadsToSpec {
        @InitialState
        public NodeState initial() {
            return new NodeState(Node.V0);
        }

        @Action(fairness = Fairness.NONE)
        public StepResult<NodeState, LiveEffect> goUnfairLoop(NodeState s) {
            if (s.phase() == Node.V0) {
                return StepResult.of(new NodeState(Node.LOOP_A), "toLoop");
            }
            if (s.phase() == Node.LOOP_A) {
                return StepResult.of(new NodeState(Node.LOOP_B), "a->b");
            }
            if (s.phase() == Node.LOOP_B) {
                return StepResult.of(new NodeState(Node.LOOP_A), "b->a");
            }
            return StepResult.disabled();
        }

        @Action(fairness = Fairness.NONE)
        public StepResult<NodeState, LiveEffect> enterP(NodeState s) {
            return s.phase() == Node.V0
                    ? StepResult.of(new NodeState(Node.IN_P), "enterP")
                    : StepResult.disabled();
        }

        @Action(fairness = Fairness.WEAK)
        public StepResult<NodeState, LiveEffect> settleQ(NodeState s) {
            return s.phase() == Node.IN_P
                    ? StepResult.of(new NodeState(Node.Q), "settleQ")
                    : StepResult.disabled();
        }

        @StatePredicate("inP")
        public boolean inP(NodeState s) {
            return s.phase() == Node.IN_P;
        }

        @StatePredicate("inQ")
        public boolean inQ(NodeState s) {
            return s.phase() == Node.Q;
        }
    }

    @Test
    void verifiesLeadsToPositiveAndVacuousCases() {
        assertThat(JavaModelChecker.verify(new ValidLeadsToSpec()).passed()).isTrue();
        assertThat(JavaModelChecker.verify(new UnreachablePLeadsToSpec()).passed()).isTrue();
        assertThat(JavaModelChecker.verify(new PImpliesQLeadsToSpec()).passed()).isTrue();
        assertThat(JavaModelChecker.verify(new UnrelatedUnfairLoopLeadsToSpec()).passed()).isTrue();
    }

    /** ADV-LIVE-08(c): P && !Q branches to Q AND to unfair loop -> LEADS_TO FAIL with prefix via IN_P. */
    @VerifiedWorkflow
    @LeadsTo(from = "inP", to = "inQ", description = "brokenResponse")
    static class BrokenLeadsToLoopSpec {
        @InitialState
        public NodeState initial() {
            return new NodeState(Node.V0);
        }

        @Action(fairness = Fairness.NONE)
        public StepResult<NodeState, LiveEffect> enterP(NodeState s) {
            return s.phase() == Node.V0
                    ? StepResult.of(new NodeState(Node.IN_P), "enterP")
                    : StepResult.disabled();
        }

        @Action(fairness = Fairness.NONE)
        public StepResult<NodeState, LiveEffect> branchToQ(NodeState s) {
            return s.phase() == Node.IN_P
                    ? StepResult.of(new NodeState(Node.Q), "toQ")
                    : StepResult.disabled();
        }

        @Action(fairness = Fairness.NONE)
        public StepResult<NodeState, LiveEffect> branchToLoop(NodeState s) {
            if (s.phase() == Node.IN_P) {
                return StepResult.of(new NodeState(Node.LOOP_A), "toLoop");
            }
            if (s.phase() == Node.LOOP_A) {
                return StepResult.of(new NodeState(Node.LOOP_B), "a->b");
            }
            if (s.phase() == Node.LOOP_B) {
                return StepResult.of(new NodeState(Node.LOOP_A), "b->a");
            }
            return StepResult.disabled();
        }

        @StatePredicate("inP")
        public boolean inP(NodeState s) {
            return s.phase() == Node.IN_P;
        }

        @StatePredicate("inQ")
        public boolean inQ(NodeState s) {
            return s.phase() == Node.Q;
        }
    }

    /** P && !Q reaches deadlock state in !Q -> LEADS_TO FAIL. */
    @VerifiedWorkflow
    @LeadsTo(from = "inP", to = "inQ")
    static class BrokenLeadsToDeadlockSpec {
        @InitialState
        public NodeState initial() {
            return new NodeState(Node.V0);
        }

        @Action(fairness = Fairness.NONE)
        public StepResult<NodeState, LiveEffect> enterP(NodeState s) {
            return s.phase() == Node.V0
                    ? StepResult.of(new NodeState(Node.IN_P), "enterP")
                    : StepResult.disabled();
        }

        @Action(fairness = Fairness.NONE)
        public StepResult<NodeState, LiveEffect> stallOut(NodeState s) {
            return s.phase() == Node.IN_P
                    ? StepResult.of(new NodeState(Node.STUCK), "stuck")
                    : StepResult.disabled();
        }

        @StatePredicate("inP")
        public boolean inP(NodeState s) {
            return s.phase() == Node.IN_P;
        }

        @StatePredicate("inQ")
        public boolean inQ(NodeState s) {
            return s.phase() == Node.Q;
        }
    }

    @VerifiedWorkflow
    @LeadsTo(from = "missingFrom", to = "inQ")
    static class MissingFromPredicateSpec {
        @InitialState
        public NodeState initial() {
            return new NodeState(Node.V0);
        }

        @StatePredicate("inQ")
        public boolean inQ(NodeState s) {
            return s.phase() == Node.Q;
        }
    }

    @VerifiedWorkflow
    @LeadsTo(from = "inP", to = "missingTo")
    static class MissingToPredicateSpec {
        @InitialState
        public NodeState initial() {
            return new NodeState(Node.V0);
        }

        @StatePredicate("inP")
        public boolean inP(NodeState s) {
            return s.phase() == Node.IN_P;
        }
    }

    @VerifiedWorkflow
    @LeadsTo(from = "inP", to = "inQ")
    static class DuplicatePredicateNameSpec {
        @InitialState
        public NodeState initial() {
            return new NodeState(Node.V0);
        }

        @StatePredicate("dup")
        public boolean p1(NodeState s) {
            return s.phase() == Node.IN_P;
        }

        @StatePredicate("dup")
        public boolean p2(NodeState s) {
            return s.phase() == Node.Q;
        }
    }

    @VerifiedWorkflow
    @LeadsTo(from = "inA", to = "inQ", description = "goodLeadsTo")
    @LeadsTo(from = "inP", to = "inQ", description = "badRepeatableLeadsTo")
    static class RepeatableLeadsToSpec {
        @InitialState
        public NodeState initial() {
            return new NodeState(Node.V0);
        }

        @Action(fairness = Fairness.NONE)
        public StepResult<NodeState, LiveEffect> goA(NodeState s) {
            return s.phase() == Node.V0
                    ? StepResult.of(new NodeState(Node.A), "toA")
                    : StepResult.disabled();
        }

        @Action(fairness = Fairness.WEAK)
        public StepResult<NodeState, LiveEffect> aToQ(NodeState s) {
            return s.phase() == Node.A
                    ? StepResult.of(new NodeState(Node.Q), "aToQ")
                    : StepResult.disabled();
        }

        @Action(fairness = Fairness.NONE)
        public StepResult<NodeState, LiveEffect> goP(NodeState s) {
            return s.phase() == Node.V0
                    ? StepResult.of(new NodeState(Node.IN_P), "toP")
                    : StepResult.disabled();
        }

        @Action(fairness = Fairness.NONE)
        public StepResult<NodeState, LiveEffect> pStuck(NodeState s) {
            return s.phase() == Node.IN_P
                    ? StepResult.of(new NodeState(Node.STUCK), "stuck")
                    : StepResult.disabled();
        }

        @StatePredicate("inA")
        public boolean inA(NodeState s) {
            return s.phase() == Node.A;
        }

        @StatePredicate("inP")
        public boolean inP(NodeState s) {
            return s.phase() == Node.IN_P;
        }

        @StatePredicate("inQ")
        public boolean inQ(NodeState s) {
            return s.phase() == Node.Q;
        }
    }

    @Test
    void catchesBrokenLeadsToAndInvalidPredicateNames() {
        // ADV-LIVE-08(c): P && !Q can reach unfair loop
        VerificationReport<NodeState> loopReport = JavaModelChecker.verify(new BrokenLeadsToLoopSpec());
        assertThat(loopReport.passed()).isFalse();
        Violation loopVio = loopReport.violations().stream()
                .filter(v -> v.kind() == Violation.Kind.LEADS_TO)
                .findFirst()
                .orElseThrow();
        assertThat(loopVio.prefix()).isNotNull();
        assertThat(loopVio.prefix().initialState()).isEqualTo(new NodeState(Node.V0));
        List<Object> prefixStates = loopVio.prefix().steps().stream()
                .map(step -> (Object) step.resultingState())
                .toList();
        assertThat(prefixStates).contains(new NodeState(Node.IN_P));
        assertThat(loopVio.cycle()).isNotEmpty();

        // Deadlock reachable from P && !Q
        VerificationReport<NodeState> deadlockReport = JavaModelChecker.verify(new BrokenLeadsToDeadlockSpec());
        assertThat(deadlockReport.passed()).isFalse();
        assertThat(deadlockReport.violations()).anyMatch(v -> v.kind() == Violation.Kind.LEADS_TO);

        // Missing predicate names & duplicates
        assertThatThrownBy(() -> JavaModelChecker.verify(new MissingFromPredicateSpec()))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("missingFrom");

        assertThatThrownBy(() -> JavaModelChecker.verify(new MissingToPredicateSpec()))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("missingTo");

        assertThatThrownBy(() -> JavaModelChecker.verify(new DuplicatePredicateNameSpec()))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("dup");

        // Repeatable @LeadsTo annotations both evaluated
        VerificationReport<NodeState> repeatableReport = JavaModelChecker.verify(new RepeatableLeadsToSpec());
        assertThat(repeatableReport.passed()).isFalse();
        assertThat(repeatableReport.violations())
                .anyMatch(v -> v.kind() == Violation.Kind.LEADS_TO);
    }

    // -------------------------------------------------------------------------
    // REQ-LIVE-005: Mermaid State Graph Export
    // -------------------------------------------------------------------------

    @VerifiedWorkflow(name = "MermaidWorkflow")
    static class MermaidPhaseSpec {
        @InitialState
        public NodeState initial() {
            return new NodeState(Node.PENDING);
        }

        @Action(fairness = Fairness.WEAK)
        public StepResult<NodeState, LiveEffect> escalate(NodeState s) {
            return s.phase() == Node.PENDING
                    ? StepResult.of(new NodeState(Node.ESCALATED), "escalated")
                    : StepResult.disabled();
        }

        @Action(fairness = Fairness.WEAK)
        public StepResult<NodeState, LiveEffect> complete(NodeState s) {
            if (s.phase() == Node.PENDING || s.phase() == Node.ESCALATED) {
                return StepResult.of(new NodeState(Node.DONE), "completed");
            }
            return StepResult.disabled();
        }
    }

    @Test
    void exportsDeterministicValidMermaidDiagram() {
        String baseline = JavaModelChecker.verify(new MermaidPhaseSpec()).graph().toMermaidDiagram();

        assertThat(baseline).startsWith("stateDiagram-v2");
        assertThat(baseline).contains("[*] -->");
        assertThat(baseline).contains("PENDING");
        assertThat(baseline).contains("ESCALATED");
        assertThat(baseline).contains("DONE");

        for (int i = 0; i < 4; i++) {
            String next = JavaModelChecker.verify(new MermaidPhaseSpec()).graph().toMermaidDiagram();
            assertThat(next).isEqualTo(baseline);
        }
    }

    @VerifiedWorkflow
    static class SingleStateNoOpMermaidSpec {
        @InitialState
        public NodeState initial() {
            return new NodeState(Node.PENDING);
        }

        @Action
        public StepResult<NodeState, LiveEffect> pingOne(NodeState s) {
            return StepResult.noOp(s, "dup:1 [special]");
        }

        @Action
        public StepResult<NodeState, LiveEffect> pingTwo(NodeState s) {
            return StepResult.noOp(s, "dup:2");
        }
    }

    @Test
    void mermaidHandlesSingleStateAndSpecialLabels() {
        VerificationReport<NodeState> report = JavaModelChecker.verify(new SingleStateNoOpMermaidSpec());
        assertThat(report.passed()).isTrue();

        String diagram = report.graph().toMermaidDiagram();
        assertThat(diagram).startsWith("stateDiagram-v2");
        assertThat(diagram).contains("[*] -->");
        assertThat(diagram).contains("PENDING");

        List<String> transitionLines = diagram.lines()
                .map(String::trim)
                .filter(line -> line.contains("-->"))
                .toList();
        assertThat(transitionLines).doesNotHaveDuplicates();
    }
}
