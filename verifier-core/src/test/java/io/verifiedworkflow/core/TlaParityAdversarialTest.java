package io.verifiedworkflow.core;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.verifiedworkflow.core.annotation.Action;
import io.verifiedworkflow.core.annotation.Eventually;
import io.verifiedworkflow.core.annotation.Fairness;
import io.verifiedworkflow.core.annotation.Goal;
import io.verifiedworkflow.core.annotation.InitialState;
import io.verifiedworkflow.core.annotation.Invariant;
import io.verifiedworkflow.core.annotation.LeadsTo;
import io.verifiedworkflow.core.annotation.StatePredicate;
import io.verifiedworkflow.core.annotation.StepInvariant;
import io.verifiedworkflow.core.annotation.Symmetric;
import io.verifiedworkflow.core.annotation.VerifiedWorkflow;
import io.verifiedworkflow.core.effect.Effect;
import io.verifiedworkflow.core.effect.StepResult;
import io.verifiedworkflow.core.engine.JavaModelChecker;
import io.verifiedworkflow.core.engine.ObservedStep;
import io.verifiedworkflow.core.engine.StateGraph;
import io.verifiedworkflow.core.engine.SymmetryCanonicalizer;
import io.verifiedworkflow.core.engine.TraceConformanceVerifier;
import io.verifiedworkflow.core.engine.VerificationOptions;
import io.verifiedworkflow.core.engine.VerificationReport;
import io.verifiedworkflow.core.engine.Violation;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;

/**
 * Independent adversarial verification suite for Phase 8:
 * REQ-V2-TLA-001, REQ-V2-TLA-002, REQ-V2-TLA-007, REQ-V2-TLA-008, REQ-V2-TLA-009
 * and all 5 adversarial matrices ADV-V2-TLA-01 through ADV-V2-TLA-05.
 */
class TlaParityAdversarialTest {

    private static final Pattern SHA256_HEX = Pattern.compile("^[0-9a-f]{64}$");

    sealed interface TlaEffect extends Effect {
        record Note(String text) implements TlaEffect {}
    }

    // =========================================================================
    // REQ-V2-TLA-001 & ADV-V2-TLA-01: @StepInvariant
    // =========================================================================

    record CounterState(int count) {}

    @VerifiedWorkflow(name = "MonotonicWithStutter")
    static class MonotonicWithStutterSpec {
        @InitialState
        public CounterState initial() {
            return new CounterState(0);
        }

        @Action(name = "increment")
        public StepResult<CounterState, TlaEffect> increment(CounterState s) {
            return s.count() < 3
                    ? StepResult.of(new CounterState(s.count() + 1), "inc")
                    : StepResult.disabled();
        }

        @Action(name = "stutterNoOp")
        public StepResult<CounterState, TlaEffect> stutterNoOp(CounterState s) {
            return StepResult.noOp(s, "stutter");
        }

        @StepInvariant("strictlyIncreases")
        public boolean strictlyIncreases(CounterState prev, CounterState next) {
            return next.count() > prev.count();
        }

        @StepInvariant("actionMatchesDelta")
        public boolean actionMatchesDelta(CounterState prev, String action, CounterState next) {
            return "increment".equals(action) && next.count() == prev.count() + 1;
        }
    }

    @Test
    void stepInvariantPassesForBothSignaturesAndIgnoresStutteringByDefault() {
        VerificationReport<CounterState> report = JavaModelChecker.verify(new MonotonicWithStutterSpec());

        assertThat(report.passed()).isTrue();
        assertThat(report.violations()).isEmpty();
        assertThat(report.distinctStates()).isEqualTo(4);
    }

    enum DiamondNode {
        START,
        L1,
        L2,
        L3,
        BAD_SRC,
        BAD_DST
    }

    record DiamondStepState(DiamondNode phase, int version) {}

    /**
     * Diamond graph:
     *   Long path (alphabetically first!): START -> L1 -> L2 -> L3 -> BAD_SRC -> BAD_DST (length 5)
     *   Short path:                        START -> BAD_SRC -> BAD_DST (length 2)
     * Only BAD_SRC -> BAD_DST violates version monotonicity -> shortest BFS trace must have 2 steps!
     */
    @VerifiedWorkflow
    static class DiamondStepInvariantViolationSpec {
        @InitialState
        public DiamondStepState initial() {
            return new DiamondStepState(DiamondNode.START, 1);
        }

        @Action(name = "aLongStep1")
        public StepResult<DiamondStepState, TlaEffect> aLongStep1(DiamondStepState s) {
            return s.phase() == DiamondNode.START
                    ? StepResult.of(new DiamondStepState(DiamondNode.L1, 2), "l1")
                    : StepResult.disabled();
        }

        @Action(name = "aLongStep2")
        public StepResult<DiamondStepState, TlaEffect> aLongStep2(DiamondStepState s) {
            return s.phase() == DiamondNode.L1
                    ? StepResult.of(new DiamondStepState(DiamondNode.L2, 3), "l2")
                    : StepResult.disabled();
        }

        @Action(name = "aLongStep3")
        public StepResult<DiamondStepState, TlaEffect> aLongStep3(DiamondStepState s) {
            return s.phase() == DiamondNode.L2
                    ? StepResult.of(new DiamondStepState(DiamondNode.L3, 4), "l3")
                    : StepResult.disabled();
        }

        @Action(name = "aLongStep4")
        public StepResult<DiamondStepState, TlaEffect> aLongStep4(DiamondStepState s) {
            return s.phase() == DiamondNode.L3
                    ? StepResult.of(new DiamondStepState(DiamondNode.BAD_SRC, 10), "l4")
                    : StepResult.disabled();
        }

        @Action(name = "zShortToBadSrc")
        public StepResult<DiamondStepState, TlaEffect> zShortToBadSrc(DiamondStepState s) {
            return s.phase() == DiamondNode.START
                    ? StepResult.of(new DiamondStepState(DiamondNode.BAD_SRC, 10), "short")
                    : StepResult.disabled();
        }

        @Action(name = "regressVersion")
        public StepResult<DiamondStepState, TlaEffect> regressVersion(DiamondStepState s) {
            return s.phase() == DiamondNode.BAD_SRC
                    ? StepResult.of(new DiamondStepState(DiamondNode.BAD_DST, 0), "regress")
                    : StepResult.disabled();
        }

        @StepInvariant("versionMonotonic")
        public boolean versionMonotonic(DiamondStepState prev, DiamondStepState next) {
            return next.version() >= prev.version();
        }
    }

    @VerifiedWorkflow
    static class StutteringIncludedViolationSpec {
        @InitialState
        public CounterState initial() {
            return new CounterState(0);
        }

        @Action
        public StepResult<CounterState, TlaEffect> stutterNoOp(CounterState s) {
            return StepResult.noOp(s, "stutter");
        }

        @StepInvariant(value = "strictWithStutter", includeStuttering = true)
        public boolean strictWithStutter(CounterState prev, CounterState next) {
            return next.count() > prev.count();
        }
    }

    @VerifiedWorkflow
    static class ThrowingStepInvariantSpec {
        @InitialState
        public CounterState initial() {
            return new CounterState(0);
        }

        @Action
        public StepResult<CounterState, TlaEffect> step(CounterState s) {
            return s.count() == 0 ? StepResult.of(new CounterState(1), "inc") : StepResult.disabled();
        }

        @StepInvariant("explodingStepCheck")
        public boolean explodingStepCheck(CounterState prev, CounterState next) {
            throw new IllegalStateException("boom");
        }
    }

    @VerifiedWorkflow
    static class BadOneArgStepInvariantSpec {
        @InitialState
        public CounterState initial() {
            return new CounterState(0);
        }

        @StepInvariant
        public boolean badSig(CounterState s) {
            return true;
        }
    }

    @VerifiedWorkflow
    static class BadMiddleTypeStepInvariantSpec {
        @InitialState
        public CounterState initial() {
            return new CounterState(0);
        }

        @StepInvariant
        public boolean badSig(CounterState prev, int actionCode, CounterState next) {
            return true;
        }
    }

    @Test
    void stepInvariantCatchesViolationsStutteringExceptionsAndBadSignatures() {
        // (a) Diamond shortest BFS trace (len 2, not len 5) ending on exact violating edge
        VerificationReport<DiamondStepState> diamondReport =
                JavaModelChecker.verify(new DiamondStepInvariantViolationSpec());
        assertThat(diamondReport.passed()).isFalse();
        assertThat(diamondReport.violations()).hasSize(1);
        Violation dv = diamondReport.violations().get(0);
        assertThat(dv.kind()).isEqualTo(Violation.Kind.STEP_INVARIANT);
        assertThat(dv.propertyName()).isEqualTo("versionMonotonic");
        assertThat(dv.prefix()).isNotNull();
        assertThat(dv.prefix().steps()).hasSize(2);
        assertThat(dv.prefix().steps().get(0).actionName()).isEqualTo("zShortToBadSrc");
        assertThat(dv.prefix().steps().get(1).actionName()).isEqualTo("regressVersion");
        assertThat(dv.prefix().finalState()).isEqualTo(new DiamondStepState(DiamondNode.BAD_DST, 0));

        // (b) includeStuttering = true catches failing noOp self-loop
        VerificationReport<CounterState> stutterReport =
                JavaModelChecker.verify(new StutteringIncludedViolationSpec());
        assertThat(stutterReport.passed()).isFalse();
        assertThat(stutterReport.violations()).hasSize(1);
        assertThat(stutterReport.violations().get(0).kind()).isEqualTo(Violation.Kind.STEP_INVARIANT);
        assertThat(stutterReport.violations().get(0).propertyName()).isEqualTo("strictWithStutter");

        // (c) Throwing @StepInvariant records STEP_INVARIANT mentioning "boom"
        VerificationReport<CounterState> boomReport = JavaModelChecker.verify(new ThrowingStepInvariantSpec());
        assertThat(boomReport.passed()).isFalse();
        assertThat(boomReport.violations()).hasSize(1);
        Violation bv = boomReport.violations().get(0);
        assertThat(bv.kind()).isEqualTo(Violation.Kind.STEP_INVARIANT);
        assertThat(bv.propertyName()).isEqualTo("explodingStepCheck");
        assertThat(bv.message()).contains("boom");

        // (d) Invalid @StepInvariant parameter signatures throw IllegalArgumentException
        assertThatThrownBy(() -> JavaModelChecker.verify(new BadOneArgStepInvariantSpec()))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> JavaModelChecker.verify(new BadMiddleTypeStepInvariantSpec()))
                .isInstanceOf(IllegalArgumentException.class);
    }

    // =========================================================================
    // REQ-V2-TLA-002 & ADV-V2-TLA-02: Multiple @InitialState
    // =========================================================================

    enum RootPhase {
        ROOT_A,
        ROOT_B,
        ROOT_C,
        DONE,
        BROKEN,
        BAD_X,
        BAD_Y,
        P_GOOD,
        P_BAD
    }

    record RootState(RootPhase phase) {}

    @VerifiedWorkflow
    static class MultiInitSetSpec {
        @InitialState
        public Set<RootState> initials() {
            return Set.of(
                    new RootState(RootPhase.ROOT_C),
                    new RootState(RootPhase.ROOT_A),
                    new RootState(RootPhase.ROOT_B));
        }

        @Action(fair = true)
        public StepResult<RootState, TlaEffect> finish(RootState s) {
            return s.phase() != RootPhase.DONE
                    ? StepResult.of(new RootState(RootPhase.DONE), "done")
                    : StepResult.disabled();
        }

        @Invariant
        public boolean neverBroken(RootState s) {
            return s.phase() != RootPhase.BROKEN;
        }

        @Eventually("reachesDone")
        public boolean reachesDone(RootState s) {
            return s.phase() == RootPhase.DONE;
        }
    }

    @VerifiedWorkflow
    static class MultiInitListWithDuplicateSpec {
        @InitialState
        public List<RootState> initials() {
            return List.of(
                    new RootState(RootPhase.ROOT_B),
                    new RootState(RootPhase.ROOT_C),
                    new RootState(RootPhase.ROOT_A),
                    new RootState(RootPhase.ROOT_B));
        }

        @Action(fair = true)
        public StepResult<RootState, TlaEffect> finish(RootState s) {
            return s.phase() != RootPhase.DONE
                    ? StepResult.of(new RootState(RootPhase.DONE), "done")
                    : StepResult.disabled();
        }

        @Eventually("reachesDone")
        public boolean reachesDone(RootState s) {
            return s.phase() == RootPhase.DONE;
        }
    }

    @VerifiedWorkflow
    static class MultiInitStreamSpec {
        @InitialState
        public Stream<RootState> initials() {
            return Stream.of(
                    new RootState(RootPhase.ROOT_C),
                    new RootState(RootPhase.ROOT_B),
                    new RootState(RootPhase.ROOT_A));
        }

        @Action(fair = true)
        public StepResult<RootState, TlaEffect> finish(RootState s) {
            return s.phase() != RootPhase.DONE
                    ? StepResult.of(new RootState(RootPhase.DONE), "done")
                    : StepResult.disabled();
        }

        @Eventually("reachesDone")
        public boolean reachesDone(RootState s) {
            return s.phase() == RootPhase.DONE;
        }
    }

    @Test
    void supportsMultipleInitialStatesFromSetListAndStream() {
        VerificationReport<RootState> setReport = JavaModelChecker.verify(new MultiInitSetSpec());
        VerificationReport<RootState> listReport = JavaModelChecker.verify(new MultiInitListWithDuplicateSpec());
        VerificationReport<RootState> streamReport = JavaModelChecker.verify(new MultiInitStreamSpec());

        RootState rA = new RootState(RootPhase.ROOT_A);
        RootState rB = new RootState(RootPhase.ROOT_B);
        RootState rC = new RootState(RootPhase.ROOT_C);
        RootState done = new RootState(RootPhase.DONE);

        for (VerificationReport<RootState> r : List.of(setReport, listReport, streamReport)) {
            assertThat(r.passed()).isTrue();
            assertThat(r.violations()).isEmpty();
            assertThat(r.distinctStates()).isEqualTo(4);
            assertThat(r.graph().initialStates()).hasSize(3).containsExactlyInAnyOrder(rA, rB, rC);
            assertThat(r.graph().initialState()).isEqualTo(r.graph().initialStates().get(0));
            assertThat(r.graph().isInitialState(rA)).isTrue();
            assertThat(r.graph().isInitialState(rB)).isTrue();
            assertThat(r.graph().isInitialState(rC)).isTrue();
            assertThat(r.graph().isInitialState(done)).isFalse();

            String mermaid = r.graph().toMermaidDiagram();
            assertThat(mermaid)
                    .contains("[*] --> ROOT_A")
                    .contains("[*] --> ROOT_B")
                    .contains("[*] --> ROOT_C");
        }

        // Canonical initial-state ordering must match across Set, List (with dup), and Stream
        assertThat(listReport.graph().initialStates()).isEqualTo(setReport.graph().initialStates());
        assertThat(streamReport.graph().initialStates()).isEqualTo(setReport.graph().initialStates());
    }

    @VerifiedWorkflow
    static class EmptySetInitSpec {
        @InitialState
        public Set<RootState> initials() {
            return Set.of();
        }
    }

    @VerifiedWorkflow
    static class EmptyListInitSpec {
        @InitialState
        public List<RootState> initials() {
            return List.of();
        }
    }

    @VerifiedWorkflow
    static class EmptyStreamInitSpec {
        @InitialState
        public Stream<RootState> initials() {
            return Stream.empty();
        }
    }

    @VerifiedWorkflow
    static class NullElementInitSpec {
        @InitialState
        public List<RootState> initials() {
            return Arrays.asList(new RootState(RootPhase.ROOT_A), null);
        }
    }

    record ListWrapState(int id, List<String> tags) {}

    @VerifiedWorkflow
    static class SecondRootMutableComponentSpec {
        @InitialState
        public List<ListWrapState> initials() {
            return List.of(
                    new ListWrapState(0, List.of("ok")),
                    new ListWrapState(1, new ArrayList<>(List.of("mutable"))));
        }
    }

    @VerifiedWorkflow
    static class SecondRootInvariantFailureSpec {
        @InitialState
        public List<RootState> initials() {
            return List.of(new RootState(RootPhase.ROOT_A), new RootState(RootPhase.ROOT_B));
        }

        @Action
        public StepResult<RootState, TlaEffect> step(RootState s) {
            if (s.phase() == RootPhase.ROOT_A) {
                return StepResult.of(new RootState(RootPhase.DONE), "a->done");
            }
            if (s.phase() == RootPhase.ROOT_B) {
                return StepResult.of(new RootState(RootPhase.BROKEN), "b->broken");
            }
            return StepResult.disabled();
        }

        @Invariant("noBrokenState")
        public boolean noBrokenState(RootState s) {
            return s.phase() != RootPhase.BROKEN;
        }
    }

    @VerifiedWorkflow
    static class SecondRootEventuallyFailureSpec {
        @InitialState
        public List<RootState> initials() {
            return List.of(new RootState(RootPhase.ROOT_A), new RootState(RootPhase.ROOT_B));
        }

        @Action(fair = true)
        public StepResult<RootState, TlaEffect> finishA(RootState s) {
            return s.phase() == RootPhase.ROOT_A
                    ? StepResult.of(new RootState(RootPhase.DONE), "a->done")
                    : StepResult.disabled();
        }

        @Action
        public StepResult<RootState, TlaEffect> enterLoop(RootState s) {
            return s.phase() == RootPhase.ROOT_B
                    ? StepResult.of(new RootState(RootPhase.BAD_X), "b->x")
                    : StepResult.disabled();
        }

        @Action
        public StepResult<RootState, TlaEffect> xToY(RootState s) {
            return s.phase() == RootPhase.BAD_X
                    ? StepResult.of(new RootState(RootPhase.BAD_Y), "x->y")
                    : StepResult.disabled();
        }

        @Action
        public StepResult<RootState, TlaEffect> yToX(RootState s) {
            return s.phase() == RootPhase.BAD_Y
                    ? StepResult.of(new RootState(RootPhase.BAD_X), "y->x")
                    : StepResult.disabled();
        }

        @Eventually("reachesDone")
        public boolean reachesDone(RootState s) {
            return s.phase() == RootPhase.DONE;
        }
    }

    @VerifiedWorkflow
    @LeadsTo(from = "inP", to = "inDone")
    static class SecondRootLeadsToFailureSpec {
        @InitialState
        public List<RootState> initials() {
            return List.of(new RootState(RootPhase.ROOT_A), new RootState(RootPhase.ROOT_B));
        }

        @Action(fair = true)
        public StepResult<RootState, TlaEffect> goodP(RootState s) {
            return s.phase() == RootPhase.ROOT_A
                    ? StepResult.of(new RootState(RootPhase.P_GOOD), "a->pgood")
                    : StepResult.disabled();
        }

        @Action(fair = true)
        public StepResult<RootState, TlaEffect> goodDone(RootState s) {
            return s.phase() == RootPhase.P_GOOD
                    ? StepResult.of(new RootState(RootPhase.DONE), "pgood->done")
                    : StepResult.disabled();
        }

        @Action
        public StepResult<RootState, TlaEffect> badP(RootState s) {
            return s.phase() == RootPhase.ROOT_B
                    ? StepResult.of(new RootState(RootPhase.P_BAD), "b->pbad")
                    : StepResult.disabled();
        }

        @Action
        public StepResult<RootState, TlaEffect> badLoopOut(RootState s) {
            return s.phase() == RootPhase.P_BAD
                    ? StepResult.of(new RootState(RootPhase.BAD_Y), "pbad->y")
                    : StepResult.disabled();
        }

        @Action
        public StepResult<RootState, TlaEffect> badLoopBack(RootState s) {
            return s.phase() == RootPhase.BAD_Y
                    ? StepResult.of(new RootState(RootPhase.P_BAD), "y->pbad")
                    : StepResult.disabled();
        }

        @StatePredicate("inP")
        public boolean inP(RootState s) {
            return s.phase() == RootPhase.P_GOOD || s.phase() == RootPhase.P_BAD;
        }

        @StatePredicate("inDone")
        public boolean inDone(RootState s) {
            return s.phase() == RootPhase.DONE;
        }
    }

    @Test
    void rejectsEmptyNullMutableMultiInitAndCatchesSecondRootFailure() {
        // (a) Empty Set / List / Stream throw IllegalStateException
        assertThatThrownBy(() -> JavaModelChecker.verify(new EmptySetInitSpec()))
                .isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> JavaModelChecker.verify(new EmptyListInitSpec()))
                .isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> JavaModelChecker.verify(new EmptyStreamInitSpec()))
                .isInstanceOf(IllegalStateException.class);

        // (b) Null element or mutable component in 2nd root throws IllegalStateException
        assertThatThrownBy(() -> JavaModelChecker.verify(new NullElementInitSpec()))
                .isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> JavaModelChecker.verify(new SecondRootMutableComponentSpec()))
                .isInstanceOf(IllegalStateException.class);

        RootState secondRoot = new RootState(RootPhase.ROOT_B);

        // (c) @Invariant failure reachable ONLY from 2nd initial state
        VerificationReport<RootState> invReport = JavaModelChecker.verify(new SecondRootInvariantFailureSpec());
        assertThat(invReport.passed()).isFalse();
        assertThat(invReport.violations()).hasSize(1);
        Violation invV = invReport.violations().get(0);
        assertThat(invV.kind()).isEqualTo(Violation.Kind.INVARIANT);
        assertThat(invV.prefix().initialState()).isEqualTo(secondRoot);

        // (d) @Eventually failure reachable ONLY from 2nd initial state
        VerificationReport<RootState> evReport = JavaModelChecker.verify(new SecondRootEventuallyFailureSpec());
        assertThat(evReport.passed()).isFalse();
        assertThat(evReport.violations()).hasSize(1);
        Violation evV = evReport.violations().get(0);
        assertThat(evV.kind()).isEqualTo(Violation.Kind.LIVENESS);
        assertThat(evV.prefix().initialState()).isEqualTo(secondRoot);

        // (e) @LeadsTo failure reachable ONLY from 2nd initial state
        VerificationReport<RootState> ltReport = JavaModelChecker.verify(new SecondRootLeadsToFailureSpec());
        assertThat(ltReport.passed()).isFalse();
        assertThat(ltReport.violations()).hasSize(1);
        Violation ltV = ltReport.violations().get(0);
        assertThat(ltV.kind()).isEqualTo(Violation.Kind.LEADS_TO);
        assertThat(ltV.prefix().initialState()).isEqualTo(secondRoot);
    }

    // =========================================================================
    // REQ-V2-TLA-007 & ADV-V2-TLA-03: Partitioned @Symmetric Reduction
    // =========================================================================

    enum SymReviewer {
        @Symmetric(group = "primary")
        ALICE,
        @Symmetric(group = "primary")
        BOB,
        SEC_ONCALL
    }

    enum ReviewPhase {
        PENDING,
        ESCALATED,
        COMPLETED
    }

    record ReviewState(ReviewPhase phase, Set<SymReviewer> approvals) {}

    @VerifiedWorkflow(name = "SymApproval")
    static class SymApprovalSpec {
        @InitialState
        public ReviewState initial() {
            return new ReviewState(ReviewPhase.PENDING, Set.of());
        }

        @Action(name = "approve", idempotent = true)
        public StepResult<ReviewState, TlaEffect> approve(ReviewState s, SymReviewer reviewer) {
            if (s.phase() == ReviewPhase.COMPLETED || reviewer == SymReviewer.SEC_ONCALL) {
                return StepResult.disabled();
            }
            if (s.approvals().contains(reviewer)) {
                return StepResult.noOp(s, "already approved");
            }
            Set<SymReviewer> next = new HashSet<>(s.approvals());
            next.add(reviewer);
            return StepResult.of(new ReviewState(s.phase(), Set.copyOf(next)), "approved by " + reviewer);
        }

        @Action(name = "escalate")
        public StepResult<ReviewState, TlaEffect> escalate(ReviewState s) {
            return s.phase() == ReviewPhase.PENDING
                    ? StepResult.of(new ReviewState(ReviewPhase.ESCALATED, s.approvals()), "escalated")
                    : StepResult.disabled();
        }

        @Action(name = "secApprove", idempotent = true)
        public StepResult<ReviewState, TlaEffect> secApprove(ReviewState s) {
            if (s.phase() != ReviewPhase.ESCALATED) {
                return StepResult.disabled();
            }
            if (s.approvals().contains(SymReviewer.SEC_ONCALL)) {
                return StepResult.noOp(s, "sec already approved");
            }
            Set<SymReviewer> next = new HashSet<>(s.approvals());
            next.add(SymReviewer.SEC_ONCALL);
            return StepResult.of(new ReviewState(s.phase(), Set.copyOf(next)), "sec approved");
        }

        @Action(name = "complete")
        public StepResult<ReviewState, TlaEffect> complete(ReviewState s) {
            if (s.phase() == ReviewPhase.COMPLETED) {
                return StepResult.disabled();
            }
            boolean twoPrimary = s.approvals().contains(SymReviewer.ALICE)
                    && s.approvals().contains(SymReviewer.BOB);
            boolean secPlusPrimary = s.phase() == ReviewPhase.ESCALATED
                    && s.approvals().contains(SymReviewer.SEC_ONCALL)
                    && (s.approvals().contains(SymReviewer.ALICE) || s.approvals().contains(SymReviewer.BOB));
            if (twoPrimary || secPlusPrimary) {
                return StepResult.of(new ReviewState(ReviewPhase.COMPLETED, s.approvals()), "completed");
            }
            return StepResult.disabled();
        }

        @Invariant("completedHasQuorum")
        public boolean completedHasQuorum(ReviewState s) {
            return s.phase() != ReviewPhase.COMPLETED || s.approvals().size() >= 2;
        }
    }

    @Test
    void symmetryReducesStateSpaceAndPreservesConformance() {
        VerificationReport<ReviewState> fullReport = JavaModelChecker.verify(
                new SymApprovalSpec(), VerificationOptions.defaults().withSymmetryReduction(false));
        VerificationReport<ReviewState> symReport = JavaModelChecker.verify(
                new SymApprovalSpec(), VerificationOptions.defaults().withSymmetryReduction(true));

        assertThat(fullReport.passed()).isTrue();
        assertThat(symReport.passed()).isTrue();
        assertThat(symReport.violations()).isEmpty();
        assertThat(symReport.distinctStates()).isLessThan(fullReport.distinctStates());
        assertThat(symReport.graph().canonicalizer()).isNotNull();
        assertThat(symReport.graph().canonicalizer().hasSymmetry()).isTrue();

        // Valid concrete trace using BOB FIRST (not canonical ALICE!) must pass TraceConformanceVerifier!
        ReviewState init = new ReviewState(ReviewPhase.PENDING, Set.of());
        List<ObservedStep<ReviewState>> bobFirstTrace = List.of(
                ObservedStep.of("approve", new ReviewState(ReviewPhase.PENDING, Set.of(SymReviewer.BOB))),
                ObservedStep.of(
                        "approve", new ReviewState(ReviewPhase.PENDING, Set.of(SymReviewer.ALICE, SymReviewer.BOB))),
                ObservedStep.of(
                        "complete",
                        new ReviewState(ReviewPhase.COMPLETED, Set.of(SymReviewer.ALICE, SymReviewer.BOB))));

        TraceConformanceVerifier.ConformanceResult conformance =
                TraceConformanceVerifier.verify(symReport.graph(), init, bobFirstTrace);
        assertThat(conformance.valid()).isTrue();
        assertThat(conformance.validatedSteps()).isEqualTo(3);
    }

    enum DualGroupActor {
        @Symmetric(group = "g1")
        A1,
        @Symmetric(group = "g1")
        A2,
        @Symmetric(group = "g2")
        B1,
        @Symmetric(group = "g2")
        B2
    }

    record DualGroupState(Set<DualGroupActor> actors) {}

    record BobBugState(Set<SymReviewer> approvals, boolean corrupted) {}

    /** Buggy spec where invariant fails ONLY when BOB acts — must still be caught under symmetry! */
    @VerifiedWorkflow
    static class BobBugSymSpec {
        @InitialState
        public BobBugState initial() {
            return new BobBugState(Set.of(), false);
        }

        @Action
        public StepResult<BobBugState, TlaEffect> approve(BobBugState s, SymReviewer reviewer) {
            if (reviewer == SymReviewer.SEC_ONCALL || s.approvals().contains(reviewer)) {
                return StepResult.disabled();
            }
            Set<SymReviewer> next = new HashSet<>(s.approvals());
            next.add(reviewer);
            boolean bugTriggered = s.corrupted() || reviewer == SymReviewer.BOB;
            return StepResult.of(new BobBugState(Set.copyOf(next), bugTriggered), "approve " + reviewer);
        }

        @Invariant("notCorrupted")
        public boolean notCorrupted(BobBugState s) {
            return !s.corrupted();
        }
    }

    @Test
    void symmetryIsolatesGroupsPreservesBugsAndRejectsTamperedTraces() {
        // (a) SEC_ONCALL is never permuted into ALICE/BOB
        SymmetryCanonicalizer<ReviewState> reviewCanon = SymmetryCanonicalizer.forStateClass(ReviewState.class);
        assertThat(reviewCanon.hasSymmetry()).isTrue();

        ReviewState secOnly = new ReviewState(ReviewPhase.ESCALATED, Set.of(SymReviewer.SEC_ONCALL));
        assertThat(reviewCanon.canonicalize(secOnly)).isEqualTo(secOnly);

        ReviewState bobOnly = new ReviewState(ReviewPhase.PENDING, Set.of(SymReviewer.BOB));
        ReviewState aliceOnly = new ReviewState(ReviewPhase.PENDING, Set.of(SymReviewer.ALICE));
        assertThat(reviewCanon.canonicalize(bobOnly)).isEqualTo(aliceOnly);

        ReviewState bobAndSec = new ReviewState(ReviewPhase.ESCALATED, Set.of(SymReviewer.BOB, SymReviewer.SEC_ONCALL));
        ReviewState aliceAndSec =
                new ReviewState(ReviewPhase.ESCALATED, Set.of(SymReviewer.ALICE, SymReviewer.SEC_ONCALL));
        assertThat(reviewCanon.canonicalize(bobAndSec)).isEqualTo(aliceAndSec);

        // (b) Distinct groups "g1" and "g2" NEVER cross-permute
        SymmetryCanonicalizer<DualGroupState> dualCanon = SymmetryCanonicalizer.forStateClass(DualGroupState.class);
        assertThat(dualCanon.hasSymmetry()).isTrue();
        assertThat(dualCanon.canonicalize(new DualGroupState(Set.of(DualGroupActor.A2))))
                .isEqualTo(new DualGroupState(Set.of(DualGroupActor.A1)));
        assertThat(dualCanon.canonicalize(new DualGroupState(Set.of(DualGroupActor.B2))))
                .isEqualTo(new DualGroupState(Set.of(DualGroupActor.B1)));
        assertThat(dualCanon.canonicalize(new DualGroupState(Set.of(DualGroupActor.B1))))
                .isEqualTo(new DualGroupState(Set.of(DualGroupActor.B1)));
        assertThat(dualCanon.canonicalize(new DualGroupState(Set.of(DualGroupActor.A2, DualGroupActor.B2))))
                .isEqualTo(new DualGroupState(Set.of(DualGroupActor.A1, DualGroupActor.B1)));

        // (c) Bug triggered when BOB acts is STILL caught under symmetryReduction = true
        VerificationReport<BobBugState> bugReport = JavaModelChecker.verify(
                new BobBugSymSpec(), VerificationOptions.defaults().withSymmetryReduction(true));
        assertThat(bugReport.passed()).isFalse();
        assertThat(bugReport.violations()).anyMatch(v -> v.kind() == Violation.Kind.INVARIANT);

        // (d) @Action(idempotent = true) on approve(BOB) does NOT false-fail under symmetryReduction = true
        VerificationReport<ReviewState> symReport = JavaModelChecker.verify(
                new SymApprovalSpec(),
                VerificationOptions.defaults().withSymmetryReduction(true).withCheckIdempotence(true));
        assertThat(symReport.passed()).isTrue();
        assertThat(symReport.violations()).noneMatch(v -> v.kind() == Violation.Kind.IDEMPOTENCE);

        // (e) Symmetry-reduced TraceConformanceVerifier STILL rejects illegal transitions & tampered states
        ReviewState init = new ReviewState(ReviewPhase.PENDING, Set.of());
        List<ObservedStep<ReviewState>> illegalCompleteTrace = List.of(
                ObservedStep.of("approve", new ReviewState(ReviewPhase.PENDING, Set.of(SymReviewer.BOB))),
                ObservedStep.of("complete", new ReviewState(ReviewPhase.COMPLETED, Set.of(SymReviewer.BOB))));
        TraceConformanceVerifier.ConformanceResult illegalResult =
                TraceConformanceVerifier.verify(symReport.graph(), init, illegalCompleteTrace);
        assertThat(illegalResult.valid()).isFalse();
        assertThat(illegalResult.validatedSteps()).isEqualTo(1);

        List<ObservedStep<ReviewState>> tamperedSecTrace = List.of(
                ObservedStep.of("approve", new ReviewState(ReviewPhase.PENDING, Set.of(SymReviewer.SEC_ONCALL))));
        TraceConformanceVerifier.ConformanceResult tamperedResult =
                TraceConformanceVerifier.verify(symReport.graph(), init, tamperedSecTrace);
        assertThat(tamperedResult.valid()).isFalse();
        assertThat(tamperedResult.validatedSteps()).isEqualTo(0);
    }

    // =========================================================================
    // REQ-V2-TLA-008 & ADV-V2-TLA-04: Canonical SHA-256 graphFingerprint()
    // =========================================================================

    record CollectionHeavyState(int step, Set<String> tags, Map<String, Integer> weights) {}

    @VerifiedWorkflow(name = "CollectionHeavy")
    static class CollectionHeavySpec {
        @InitialState
        public CollectionHeavyState initial() {
            return new CollectionHeavyState(
                    0,
                    Set.of("delta", "alpha", "gamma", "beta"),
                    Map.of("k4", 4, "k1", 1, "k3", 3, "k2", 2));
        }

        @Action(name = "advance", fairness = Fairness.WEAK)
        public StepResult<CollectionHeavyState, TlaEffect> advance(CollectionHeavyState s) {
            if (s.step() >= 2) {
                return StepResult.disabled();
            }
            return StepResult.of(
                    new CollectionHeavyState(
                            s.step() + 1,
                            Set.of("zeta", "alpha", "beta", "step" + s.step()),
                            Map.of("z", s.step() + 10, "a", 1, "m", s.step())),
                    "step");
        }
    }

    @Test
    void graphFingerprintIsValidSha256AndDeterministic() {
        Set<String> observedFingerprints = new LinkedHashSet<>();

        for (int run = 0; run < 5; run++) {
            VerificationReport<CollectionHeavyState> r1 = JavaModelChecker.verify(
                    new CollectionHeavySpec(), VerificationOptions.defaults().withWorkers(1));
            VerificationReport<CollectionHeavyState> r4 = JavaModelChecker.verify(
                    new CollectionHeavySpec(), VerificationOptions.defaults().withWorkers(4));

            assertThat(r1.graphFingerprint()).matches(SHA256_HEX);
            assertThat(r1.graphFingerprint()).isEqualTo(r1.graph().fingerprint());
            assertThat(r4.graphFingerprint()).matches(SHA256_HEX);
            assertThat(r4.graphFingerprint()).isEqualTo(r4.graph().fingerprint());
            assertThat(r4.graphFingerprint()).isEqualTo(r1.graphFingerprint());

            observedFingerprints.add(r1.graphFingerprint());
            observedFingerprints.add(r4.graphFingerprint());
        }

        assertThat(observedFingerprints).hasSize(1);
    }

    enum FpNode {
        A,
        B,
        C,
        C_ALT
    }

    record FpState(FpNode phase) {}

    @VerifiedWorkflow
    static class FpBaseSpec {
        @InitialState
        public FpState initial() {
            return new FpState(FpNode.A);
        }

        @Action(name = "step", fairness = Fairness.WEAK, fairGroup = "fg")
        public StepResult<FpState, TlaEffect> step(FpState s) {
            if (s.phase() == FpNode.A) {
                return StepResult.of(new FpState(FpNode.B), "a->b");
            }
            if (s.phase() == FpNode.B) {
                return StepResult.of(new FpState(FpNode.C), "b->c");
            }
            return StepResult.disabled();
        }
    }

    /** Behavioral delta (a): B transitions to C_ALT instead of C. */
    @VerifiedWorkflow
    static class FpTransitionDeltaSpec {
        @InitialState
        public FpState initial() {
            return new FpState(FpNode.A);
        }

        @Action(name = "step", fairness = Fairness.WEAK, fairGroup = "fg")
        public StepResult<FpState, TlaEffect> step(FpState s) {
            if (s.phase() == FpNode.A) {
                return StepResult.of(new FpState(FpNode.B), "a->b");
            }
            if (s.phase() == FpNode.B) {
                return StepResult.of(new FpState(FpNode.C_ALT), "b->calt");
            }
            return StepResult.disabled();
        }
    }

    /** Behavioral delta (b): Action renamed from "step" to "renamedStep". */
    @VerifiedWorkflow
    static class FpRenamedActionSpec {
        @InitialState
        public FpState initial() {
            return new FpState(FpNode.A);
        }

        @Action(name = "renamedStep", fairness = Fairness.WEAK, fairGroup = "fg")
        public StepResult<FpState, TlaEffect> step(FpState s) {
            if (s.phase() == FpNode.A) {
                return StepResult.of(new FpState(FpNode.B), "a->b");
            }
            if (s.phase() == FpNode.B) {
                return StepResult.of(new FpState(FpNode.C), "b->c");
            }
            return StepResult.disabled();
        }
    }

    /** Behavioral delta (c): Fairness changed from WEAK to STRONG. */
    @VerifiedWorkflow
    static class FpFairnessDeltaSpec {
        @InitialState
        public FpState initial() {
            return new FpState(FpNode.A);
        }

        @Action(name = "step", fairness = Fairness.STRONG, fairGroup = "fg")
        public StepResult<FpState, TlaEffect> step(FpState s) {
            if (s.phase() == FpNode.A) {
                return StepResult.of(new FpState(FpNode.B), "a->b");
            }
            if (s.phase() == FpNode.B) {
                return StepResult.of(new FpState(FpNode.C), "b->c");
            }
            return StepResult.disabled();
        }
    }

    /** Behavioral delta (d): Extra initial state B added to initial state set. */
    @VerifiedWorkflow
    static class FpExtraInitSpec {
        @InitialState
        public Set<FpState> initial() {
            return Set.of(new FpState(FpNode.A), new FpState(FpNode.B));
        }

        @Action(name = "step", fairness = Fairness.WEAK, fairGroup = "fg")
        public StepResult<FpState, TlaEffect> step(FpState s) {
            if (s.phase() == FpNode.A) {
                return StepResult.of(new FpState(FpNode.B), "a->b");
            }
            if (s.phase() == FpNode.B) {
                return StepResult.of(new FpState(FpNode.C), "b->c");
            }
            return StepResult.disabled();
        }
    }

    @Test
    void graphFingerprintChangesOnAnyBehavioralDelta() {
        String fpBase = JavaModelChecker.verify(new FpBaseSpec()).graphFingerprint();
        String fpTrans = JavaModelChecker.verify(new FpTransitionDeltaSpec()).graphFingerprint();
        String fpRename = JavaModelChecker.verify(new FpRenamedActionSpec()).graphFingerprint();
        String fpFair = JavaModelChecker.verify(new FpFairnessDeltaSpec()).graphFingerprint();
        String fpInit = JavaModelChecker.verify(new FpExtraInitSpec()).graphFingerprint();

        List<String> all = List.of(fpBase, fpTrans, fpRename, fpFair, fpInit);
        for (String fp : all) {
            assertThat(fp).matches(SHA256_HEX);
        }
        assertThat(Set.copyOf(all)).hasSize(5);
    }

    // =========================================================================
    // REQ-V2-TLA-009 & ADV-V2-TLA-05: Deterministic Parallel BFS
    // =========================================================================

    record GridState(int x, int y, Set<String> visitedTags) {}

    /** Rich 36-state 2D grid workflow for testing parallel BFS determinism on passing specs. */
    @VerifiedWorkflow(name = "ParallelGridPass")
    static class ParallelGridPassSpec {
        @InitialState
        public GridState initial() {
            return new GridState(0, 0, Set.of("start"));
        }

        @Action(name = "moveRight", fairness = Fairness.WEAK, fairGroup = "progress")
        public StepResult<GridState, TlaEffect> moveRight(GridState s) {
            if (s.x() >= 5) {
                return StepResult.disabled();
            }
            int nx = s.x() + 1;
            return StepResult.of(
                    new GridState(nx, s.y(), Set.of("start", "x" + nx, "y" + s.y())),
                    "right");
        }

        @Action(name = "moveUp", fairness = Fairness.WEAK, fairGroup = "progress")
        public StepResult<GridState, TlaEffect> moveUp(GridState s) {
            if (s.y() >= 5) {
                return StepResult.disabled();
            }
            int ny = s.y() + 1;
            return StepResult.of(
                    new GridState(s.x(), ny, Set.of("start", "x" + s.x(), "y" + ny)),
                    "up");
        }

        @Invariant("withinGrid")
        public boolean withinGrid(GridState s) {
            return s.x() >= 0 && s.x() <= 5 && s.y() >= 0 && s.y() <= 5;
        }

        @StepInvariant("manhattanMonotonic")
        public boolean manhattanMonotonic(GridState prev, GridState next) {
            return (next.x() + next.y()) == (prev.x() + prev.y()) + 1;
        }

        @Eventually("reachesTopRight")
        public boolean reachesTopRight(GridState s) {
            return s.x() == 5 && s.y() == 5;
        }

        @Goal("reachCorner")
        public boolean reachCorner(GridState s) {
            return s.x() == 5 && s.y() == 5;
        }

        @Goal("reachMidpoint")
        public boolean reachMidpoint(GridState s) {
            return s.x() == 2 && s.y() == 3;
        }
    }

    /** Multi-violation spec with diamond invariant failure + liveness failure + goal trace. */
    @VerifiedWorkflow(name = "ParallelDiamondFail")
    static class ParallelDiamondFailSpec {
        @InitialState
        public GridState initial() {
            return new GridState(0, 0, Set.of("init"));
        }

        @Action(name = "stepX")
        public StepResult<GridState, TlaEffect> stepX(GridState s) {
            if (s.x() >= 3) {
                return StepResult.disabled();
            }
            return StepResult.of(new GridState(s.x() + 1, s.y(), Set.of("init", "x")), "x");
        }

        @Action(name = "stepY")
        public StepResult<GridState, TlaEffect> stepY(GridState s) {
            if (s.y() >= 3) {
                return StepResult.disabled();
            }
            return StepResult.of(new GridState(s.x(), s.y() + 1, Set.of("init", "y")), "y");
        }

        @Invariant("sumBelowFive")
        public boolean sumBelowFive(GridState s) {
            return s.x() + s.y() < 5;
        }

        @Eventually("neverReached")
        public boolean neverReached(GridState s) {
            return s.x() == 99;
        }

        @Goal("reachDiag")
        public boolean reachDiag(GridState s) {
            return s.x() == 2 && s.y() == 2;
        }
    }

    @Test
    void parallelBfsMatchesSerialGraphAndFingerprint() {
        // 1. Passing spec: workers = 1 vs workers = 4
        VerificationReport<GridState> pass1 = JavaModelChecker.verify(
                new ParallelGridPassSpec(), VerificationOptions.defaults().withWorkers(1));
        VerificationReport<GridState> pass4 = JavaModelChecker.verify(
                new ParallelGridPassSpec(), VerificationOptions.defaults().withWorkers(4));

        assertThat(pass1.passed()).isTrue();
        assertThat(pass4.passed()).isTrue();
        assertThat(pass4.distinctStates()).isEqualTo(pass1.distinctStates());
        assertThat(pass4.totalTransitions()).isEqualTo(pass1.totalTransitions());
        assertThat(pass4.maxDepth()).isEqualTo(pass1.maxDepth());
        assertThat(pass4.violations()).isEqualTo(pass1.violations());
        assertThat(pass4.goalTraces()).isEqualTo(pass1.goalTraces());
        assertThat(pass4.graph().toMermaidDiagram()).isEqualTo(pass1.graph().toMermaidDiagram());
        assertThat(pass4.graphFingerprint()).matches(SHA256_HEX);
        assertThat(pass4.graphFingerprint()).isEqualTo(pass1.graphFingerprint());

        // 2. Failing spec: workers = 1 vs workers = 4
        VerificationReport<GridState> fail1 = JavaModelChecker.verify(
                new ParallelDiamondFailSpec(), VerificationOptions.defaults().withWorkers(1));
        VerificationReport<GridState> fail4 = JavaModelChecker.verify(
                new ParallelDiamondFailSpec(), VerificationOptions.defaults().withWorkers(4));

        assertThat(fail1.passed()).isFalse();
        assertThat(fail4.passed()).isFalse();
        assertThat(fail4.distinctStates()).isEqualTo(fail1.distinctStates());
        assertThat(fail4.totalTransitions()).isEqualTo(fail1.totalTransitions());
        assertThat(fail4.maxDepth()).isEqualTo(fail1.maxDepth());
        assertThat(fail4.violations()).isEqualTo(fail1.violations());
        assertThat(fail4.goalTraces()).isEqualTo(fail1.goalTraces());
        assertThat(fail4.graph().toMermaidDiagram()).isEqualTo(fail1.graph().toMermaidDiagram());
        assertThat(fail4.graphFingerprint()).matches(SHA256_HEX);
        assertThat(fail4.graphFingerprint()).isEqualTo(fail1.graphFingerprint());
    }

    @VerifiedWorkflow
    static class UnboundedCounterSpec {
        @InitialState
        public CounterState initial() {
            return new CounterState(0);
        }

        @Action
        public StepResult<CounterState, TlaEffect> plusOne(CounterState s) {
            return StepResult.of(new CounterState(s.count() + 1), "+1");
        }

        @Action
        public StepResult<CounterState, TlaEffect> plusTwo(CounterState s) {
            return StepResult.of(new CounterState(s.count() + 2), "+2");
        }
    }

    @VerifiedWorkflow
    static class SingleStateSpec {
        @InitialState
        public CounterState initial() {
            return new CounterState(0);
        }

        @Invariant
        public boolean zeroOnly(CounterState s) {
            return s.count() == 0;
        }
    }

    @Test
    void parallelBfsRespectsMaxStatesAndRejectsInvalidWorkers() {
        // (a) Unbounded counter with workers = 4, maxStates = 50 -> STATE_LIMIT and distinctStates <= 50
        VerificationReport<CounterState> limitReport = JavaModelChecker.verify(
                new UnboundedCounterSpec(),
                VerificationOptions.defaults().withWorkers(4).withMaxStates(50));
        assertThat(limitReport.passed()).isFalse();
        assertThat(limitReport.distinctStates()).isLessThanOrEqualTo(50);
        assertThat(limitReport.violations()).anyMatch(v -> v.kind() == Violation.Kind.STATE_LIMIT);

        // (b) withWorkers(0) and withWorkers(-2) throw IllegalArgumentException
        assertThatThrownBy(() -> VerificationOptions.defaults().withWorkers(0))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> VerificationOptions.defaults().withWorkers(-2))
                .isInstanceOf(IllegalArgumentException.class);

        // (c) 1-state spec with workers = 8 passes cleanly
        VerificationReport<CounterState> singleReport = JavaModelChecker.verify(
                new SingleStateSpec(), VerificationOptions.defaults().withWorkers(8));
        assertThat(singleReport.passed()).isTrue();
        assertThat(singleReport.distinctStates()).isEqualTo(1);
        assertThat(singleReport.violations()).isEmpty();
    }
}
