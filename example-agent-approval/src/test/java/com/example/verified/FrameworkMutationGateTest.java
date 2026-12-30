package com.example.verified;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.example.verified.ledger.LedgerRefundBuggySpec;
import com.example.verified.ledger.LedgerRefundSpec;
import com.example.verified.ledger.LedgerRefundSpec.LedgerState;
import com.example.verified.spec.AgentActionSpec;
import com.example.verified.spec.ApprovalEffect;
import com.example.verified.spec.ApprovalState;
import com.example.verified.spec.ExternalState;
import com.example.verified.spec.Reviewer;
import com.example.verified.spec.WorkflowPhase;
import io.verifiedworkflow.core.annotation.Absorbing;
import io.verifiedworkflow.core.annotation.Action;
import io.verifiedworkflow.core.annotation.Eventually;
import io.verifiedworkflow.core.annotation.EventuallyAlways;
import io.verifiedworkflow.core.annotation.Fairness;
import io.verifiedworkflow.core.annotation.InitialState;
import io.verifiedworkflow.core.annotation.Invariant;
import io.verifiedworkflow.core.annotation.LeadsTo;
import io.verifiedworkflow.core.annotation.Range;
import io.verifiedworkflow.core.annotation.StatePredicate;
import io.verifiedworkflow.core.annotation.StepInvariant;
import io.verifiedworkflow.core.annotation.Symmetric;
import io.verifiedworkflow.core.annotation.VerifiedWorkflow;
import io.verifiedworkflow.core.effect.Effect;
import io.verifiedworkflow.core.effect.StepResult;
import io.verifiedworkflow.core.engine.JavaModelChecker;
import io.verifiedworkflow.core.engine.SymmetryCanonicalizer;
import io.verifiedworkflow.core.engine.TraceStep;
import io.verifiedworkflow.core.engine.VerificationOptions;
import io.verifiedworkflow.core.engine.VerificationReport;
import io.verifiedworkflow.core.engine.Violation;
import io.verifiedworkflow.core.property.PropertyExplorer;
import io.verifiedworkflow.core.property.PropertyOptions;
import io.verifiedworkflow.core.property.PropertyReport;
import io.verifiedworkflow.core.purity.PurityRules;
import java.lang.reflect.Field;
import java.math.BigDecimal;
import java.util.Objects;
import java.util.Set;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;

/**
 * V2 Anti-Vacuous Mutation / Sabotage Gate (SRS-TVJ-002 Section 6.3.4, Mutations M9-M16; GATE-V2-08).
 * Proves that every v2 verification mechanism kills its corresponding surgical sabotage
 * with the exact expected Violation.Kind, ArchUnit AssertionError, or fingerprint/shrinking oracle.
 */
class FrameworkMutationGateTest {

    private static final Pattern SHA256_HEX = Pattern.compile("^[0-9a-f]{64}$");

    // -------------------------------------------------------------------------
    // M9: Recursive Emerson-Lei sub-cycle trap (kills naive one-shot SF bug)
    // -------------------------------------------------------------------------

    @Test
    void mutationM9RecursiveEmersonLeiSubCycleCaught() {
        // Maximal SCC {A, B, D}: SF group enabled ONLY at A (A -> Q), disabled at B & D,
        // while B <-> D forms an infinite sub-cycle inside the maximal SCC.
        // A naive one-shot SF check discards {A, B, D} and falsely passes; recursive
        // Emerson-Lei eliminates A and isolates the fair sub-cycle inside {B, D}.
        VerificationReport<M9State> report = JavaModelChecker.verify(new M9RecursiveSfSubCycleSpec());

        assertThat(report.passed())
                .as("M9: Recursive Emerson-Lei solver must reject sub-cycle {B, D} inside SCC {A, B, D}")
                .isFalse();
        assertThat(report.violations())
                .anySatisfy(v -> {
                    assertThat(v.kind()).isEqualTo(Violation.Kind.LIVENESS);
                    assertThat(v.propertyName()).isEqualTo("eventuallyReachesQ");
                    assertThat(v.prefix()).isNotNull();
                    assertThat(v.cycle()).isNotEmpty();
                    for (TraceStep<?> step : v.cycle()) {
                        assertThat(step.resultingState()).isInstanceOf(M9State.class);
                        M9Node node = ((M9State) step.resultingState()).node();
                        assertThat(node)
                                .as("Lasso cycle must remain strictly inside sub-cycle {B, D} after eliminating A")
                                .isIn(M9Node.B, M9Node.D);
                    }
                });

        // Positive contrast: removing only the D -> B sub-cycle edge forces every infinite run
        // through A where SF is enabled infinitely often, so the exact same SF engine passes.
        VerificationReport<M9State> soundReport =
                JavaModelChecker.verify(new M9NoSubCycleSoundSfSpec());
        assertThat(soundReport.passed())
                .as("Without the {B, D} sub-cycle, SF at A forces reaching Q")
                .isTrue();
    }

    public enum M9Node {
        A,
        B,
        D,
        Q
    }

    public record M9State(M9Node node) {
        public M9State {
            Objects.requireNonNull(node);
        }
    }

    @VerifiedWorkflow(name = "M9RecursiveSfSubCycle")
    static final class M9RecursiveSfSubCycleSpec {

        @InitialState
        public M9State initialState() {
            return new M9State(M9Node.A);
        }

        @Action
        public StepResult<M9State, Effect> aToB(M9State s) {
            return s.node() == M9Node.A
                    ? StepResult.of(new M9State(M9Node.B), "A -> B")
                    : StepResult.disabled();
        }

        @Action
        public StepResult<M9State, Effect> bToD(M9State s) {
            return s.node() == M9Node.B
                    ? StepResult.of(new M9State(M9Node.D), "B -> D")
                    : StepResult.disabled();
        }

        @Action
        public StepResult<M9State, Effect> dToB(M9State s) {
            return s.node() == M9Node.D
                    ? StepResult.of(new M9State(M9Node.B), "D -> B (sub-cycle)")
                    : StepResult.disabled();
        }

        @Action
        public StepResult<M9State, Effect> dToA(M9State s) {
            return s.node() == M9Node.D
                    ? StepResult.of(new M9State(M9Node.A), "D -> A (closes maximal SCC {A,B,D})")
                    : StepResult.disabled();
        }

        @Action(fairness = Fairness.STRONG, fairGroup = "sfEscape")
        public StepResult<M9State, Effect> sfEscapeFromA(M9State s) {
            return s.node() == M9Node.A
                    ? StepResult.of(new M9State(M9Node.Q), "SF exit A -> Q")
                    : StepResult.disabled();
        }

        @Eventually("eventuallyReachesQ")
        public boolean eventuallyReachesQ(M9State s) {
            return s.node() == M9Node.Q;
        }
    }

    @VerifiedWorkflow(name = "M9NoSubCycleSoundSf")
    static final class M9NoSubCycleSoundSfSpec {

        @InitialState
        public M9State initialState() {
            return new M9State(M9Node.A);
        }

        @Action(fairness = Fairness.WEAK)
        public StepResult<M9State, Effect> aToB(M9State s) {
            return s.node() == M9Node.A
                    ? StepResult.of(new M9State(M9Node.B), "A -> B")
                    : StepResult.disabled();
        }

        @Action(fairness = Fairness.WEAK)
        public StepResult<M9State, Effect> bToD(M9State s) {
            return s.node() == M9Node.B
                    ? StepResult.of(new M9State(M9Node.D), "B -> D")
                    : StepResult.disabled();
        }

        @Action(fairness = Fairness.WEAK)
        public StepResult<M9State, Effect> dToA(M9State s) {
            return s.node() == M9Node.D
                    ? StepResult.of(new M9State(M9Node.A), "D -> A")
                    : StepResult.disabled();
        }

        @Action(fairness = Fairness.STRONG, fairGroup = "sfEscape")
        public StepResult<M9State, Effect> sfEscapeFromA(M9State s) {
            return s.node() == M9Node.A
                    ? StepResult.of(new M9State(M9Node.Q), "SF exit A -> Q")
                    : StepResult.disabled();
        }

        @Eventually("eventuallyReachesQ")
        public boolean eventuallyReachesQ(M9State s) {
            return s.node() == M9Node.Q;
        }
    }

    // -------------------------------------------------------------------------
    // M10: Mutated AgentActionSpec decrementing version / regressing RolledBack
    // -------------------------------------------------------------------------

    @Test
    void mutationM10StepInvariantVersionDecrementAndStateRegressionCaught() {
        // Baseline production AgentActionSpec satisfies all @StepInvariant rules
        VerificationReport<ApprovalState> baseline = JavaModelChecker.verify(new AgentActionSpec());
        assertThat(baseline.passed()).isTrue();

        // M10a: Mutated action decrements plan version (2 -> 1)
        VerificationReport<ApprovalState> versionDecrementReport =
                JavaModelChecker.verify(new M10VersionDecrementSpec());
        assertThat(versionDecrementReport.passed())
                .as("M10a: Decrementing version must fail @StepInvariant")
                .isFalse();
        assertThat(versionDecrementReport.violations())
                .anySatisfy(v -> {
                    assertThat(v.kind()).isEqualTo(Violation.Kind.STEP_INVARIANT);
                    assertThat(v.propertyName()).isEqualTo("Plan version never decreases");
                    assertThat(v.prefix()).isNotNull();
                    assertThat(v.prefix().steps()).isNotEmpty();
                    assertThat(v.prefix().hasAction("sabotageDecrementVersion")).isTrue();
                });

        // M10b: Mutated action regresses externalState from RolledBack -> Applied
        VerificationReport<ApprovalState> externalRegressReport =
                JavaModelChecker.verify(new M10ExternalStateRegressionSpec());
        assertThat(externalRegressReport.passed())
                .as("M10b: Regressing externalState from RolledBack to Applied must fail @StepInvariant")
                .isFalse();
        assertThat(externalRegressReport.violations())
                .anySatisfy(v -> {
                    assertThat(v.kind()).isEqualTo(Violation.Kind.STEP_INVARIANT);
                    assertThat(v.propertyName()).isEqualTo("External state never regresses from RolledBack");
                    assertThat(v.prefix()).isNotNull();
                    assertThat(v.prefix().steps()).isNotEmpty();
                    assertThat(v.prefix().hasAction("sabotageRegressRolledBack")).isTrue();
                });
    }

    @VerifiedWorkflow(name = "M10VersionDecrement")
    static final class M10VersionDecrementSpec {

        private final AgentActionSpec base = new AgentActionSpec();

        @InitialState
        public ApprovalState initialState() {
            return base.initialState();
        }

        @Action
        public StepResult<ApprovalState, ApprovalEffect> agentAmendPlan(ApprovalState s) {
            return base.agentAmendPlan(s);
        }

        // SABOTAGE M10a: decrements plan version from 2 back to 1
        @Action
        public StepResult<ApprovalState, ApprovalEffect> sabotageDecrementVersion(ApprovalState s) {
            if (s.phase() != WorkflowPhase.PendingReview || s.version() <= 1) {
                return StepResult.disabled();
            }
            ApprovalState regressed = new ApprovalState(
                    s.phase(),
                    s.version() - 1,
                    s.approvals(),
                    s.abortRequested(),
                    s.externalState(),
                    s.executedVersion(),
                    s.attempts());
            return StepResult.of(regressed, "sabotage: version decremented");
        }

        @StepInvariant("Plan version never decreases")
        public boolean versionNeverDecreases(ApprovalState prev, ApprovalState next) {
            return base.versionNeverDecreases(prev, next);
        }
    }

    @VerifiedWorkflow(name = "M10ExternalStateRegression")
    static final class M10ExternalStateRegressionSpec {

        private final AgentActionSpec base = new AgentActionSpec();

        @InitialState
        public ApprovalState initialState() {
            return new ApprovalState(
                    WorkflowPhase.RolledBack,
                    1,
                    Set.of(Reviewer.ALICE, Reviewer.BOB),
                    true,
                    ExternalState.RolledBack,
                    1,
                    1);
        }

        // SABOTAGE M10b: regresses externalState from RolledBack to Applied
        @Action
        public StepResult<ApprovalState, ApprovalEffect> sabotageRegressRolledBack(ApprovalState s) {
            if (s.externalState() != ExternalState.RolledBack) {
                return StepResult.disabled();
            }
            ApprovalState regressed = new ApprovalState(
                    WorkflowPhase.Completed,
                    s.version(),
                    s.approvals(),
                    false,
                    ExternalState.Applied,
                    s.executedVersion(),
                    s.attempts());
            return StepResult.of(regressed, "sabotage: externalState regressed from RolledBack to Applied");
        }

        @StepInvariant("External state never regresses from RolledBack")
        public boolean externalStateNeverRegressesFromRolledBack(ApprovalState prev, ApprovalState next) {
            return base.externalStateNeverRegressesFromRolledBack(prev, next);
        }
    }

    // -------------------------------------------------------------------------
    // M11: SEC_ONCALL misannotated as @Symmetric(group = "primary")
    // -------------------------------------------------------------------------

    @Test
    void mutationM11SecOncallMisannotatedAsPrimarySymmetricCaught() throws Exception {
        // Sabotaged enum: SEC_ONCALL wrongly shares @Symmetric(group = "primary") with ALICE/BOB
        Field mutatedSecField = MutatedReviewer.class.getField("SEC_ONCALL");
        Symmetric mutatedSecSym = mutatedSecField.getAnnotation(Symmetric.class);
        assertThat(mutatedSecSym).isNotNull();
        assertThat(mutatedSecSym.group()).isEqualTo("primary");

        SymmetryCanonicalizer<M11MutatedState> mutatedCanon =
                SymmetryCanonicalizer.forStateClass(M11MutatedState.class);
        assertThat(mutatedCanon.hasSymmetry()).isTrue();

        M11MutatedState mutatedSecState =
                new M11MutatedState(WorkflowPhase.Escalated, Set.of(MutatedReviewer.SEC_ONCALL));
        M11MutatedState collapsed = mutatedCanon.canonicalize(mutatedSecState);
        assertThat(collapsed.approvals())
                .as("M11 sabotage collapses SEC_ONCALL into ALICE, breaking escalation isolation")
                .containsExactly(MutatedReviewer.ALICE);

        // Production Reviewer: ALICE & BOB are @Symmetric(group = "primary"), SEC_ONCALL has NO @Symmetric
        Field prodAliceField = Reviewer.class.getField("ALICE");
        Field prodBobField = Reviewer.class.getField("BOB");
        Field prodSecField = Reviewer.class.getField("SEC_ONCALL");

        assertThat(prodAliceField.getAnnotation(Symmetric.class)).isNotNull();
        assertThat(prodAliceField.getAnnotation(Symmetric.class).group()).isEqualTo("primary");
        assertThat(prodBobField.getAnnotation(Symmetric.class)).isNotNull();
        assertThat(prodBobField.getAnnotation(Symmetric.class).group()).isEqualTo("primary");
        assertThat(prodSecField.getAnnotation(Symmetric.class))
                .as("Production Reviewer.SEC_ONCALL must NOT have @Symmetric")
                .isNull();

        SymmetryCanonicalizer<ApprovalState> prodCanon =
                SymmetryCanonicalizer.forStateClass(ApprovalState.class);
        assertThat(prodCanon.hasSymmetry()).isTrue();

        ApprovalState prodSecState = new ApprovalState(
                WorkflowPhase.Escalated,
                1,
                Set.of(Reviewer.SEC_ONCALL),
                false,
                ExternalState.NotApplied,
                0,
                0);
        ApprovalState canonicalProdSec = prodCanon.canonicalize(prodSecState);
        assertThat(canonicalProdSec.approvals())
                .as("Production SEC_ONCALL must remain invariant under SymmetryCanonicalizer")
                .containsExactly(Reviewer.SEC_ONCALL);

        ApprovalState prodBobState = new ApprovalState(
                WorkflowPhase.PendingReview,
                1,
                Set.of(Reviewer.BOB),
                false,
                ExternalState.NotApplied,
                0,
                0);
        ApprovalState canonicalProdBob = prodCanon.canonicalize(prodBobState);
        assertThat(canonicalProdBob.approvals())
                .as("Production primary reviewer BOB still canonicalizes to ALICE")
                .containsExactly(Reviewer.ALICE);
    }

    public enum MutatedReviewer {
        @Symmetric(group = "primary")
        ALICE,
        @Symmetric(group = "primary")
        BOB,
        // SABOTAGE M11: escalation-only reviewer erroneously placed in primary symmetry group
        @Symmetric(group = "primary")
        SEC_ONCALL
    }

    public record M11MutatedState(WorkflowPhase phase, Set<MutatedReviewer> approvals) {
        public M11MutatedState {
            Objects.requireNonNull(phase);
            approvals = approvals == null ? Set.of() : Set.copyOf(approvals);
        }
    }

    // -------------------------------------------------------------------------
    // M12: Sealed effect hierarchy adding unemitted 4th subtype NotifySlack
    // -------------------------------------------------------------------------

    @Test
    void mutationM12DeadEffectSubtypeCaught() {
        VerificationReport<M12State> report = JavaModelChecker.verify(
                new M12DeadEffectSpec(),
                VerificationOptions.defaults().withCheckDeadEffects(true));

        assertThat(report.passed())
                .as("M12: Unemitted sealed effect subtype NotifySlack must fail checkDeadEffects=true")
                .isFalse();
        assertThat(report.deadEffectTypes())
                .containsExactly(M12ApprovalEffect.NotifySlack.class);
        assertThat(report.emittedEffectTypes())
                .containsExactlyInAnyOrder(
                        M12ApprovalEffect.ExecuteTool.class,
                        M12ApprovalEffect.ProbeToolStatus.class,
                        M12ApprovalEffect.CompensateTool.class);
        assertThat(report.violations())
                .anySatisfy(v -> {
                    assertThat(v.kind()).isEqualTo(Violation.Kind.DEAD_EFFECT);
                    assertThat(v.propertyName() + " " + v.message()).contains("NotifySlack");
                });

        // Positive contrast: production AgentActionSpec emits all 3 ApprovalEffect subtypes with 0 dead effects
        VerificationReport<ApprovalState> prodReport = JavaModelChecker.verify(
                new AgentActionSpec(),
                VerificationOptions.defaults().withCheckDeadEffects(true));
        assertThat(prodReport.passed()).isTrue();
        assertThat(prodReport.deadEffectTypes()).isEmpty();
        assertThat(prodReport.emittedEffectTypes())
                .containsExactlyInAnyOrder(
                        ApprovalEffect.ExecuteTool.class,
                        ApprovalEffect.ProbeToolStatus.class,
                        ApprovalEffect.CompensateTool.class);
    }

    public sealed interface M12ApprovalEffect extends Effect permits
            M12ApprovalEffect.ExecuteTool,
            M12ApprovalEffect.ProbeToolStatus,
            M12ApprovalEffect.CompensateTool,
            M12ApprovalEffect.NotifySlack {

        record ExecuteTool(int version, int attempt) implements M12ApprovalEffect {}

        record ProbeToolStatus(int version) implements M12ApprovalEffect {}

        record CompensateTool(int version) implements M12ApprovalEffect {}

        // SABOTAGE M12: permitted sealed subtype never emitted by any reachable transition
        record NotifySlack(String channel) implements M12ApprovalEffect {}
    }

    public record M12State(int step) {}

    @VerifiedWorkflow(name = "M12DeadEffect")
    static final class M12DeadEffectSpec {

        @InitialState
        public M12State initialState() {
            return new M12State(0);
        }

        @Action
        public StepResult<M12State, M12ApprovalEffect> emitExecute(M12State s) {
            return s.step() == 0
                    ? StepResult.of(new M12State(1), new M12ApprovalEffect.ExecuteTool(1, 1), "exec")
                    : StepResult.disabled();
        }

        @Action
        public StepResult<M12State, M12ApprovalEffect> emitProbe(M12State s) {
            return s.step() == 1
                    ? StepResult.of(new M12State(2), new M12ApprovalEffect.ProbeToolStatus(1), "probe")
                    : StepResult.disabled();
        }

        @Action
        public StepResult<M12State, M12ApprovalEffect> emitCompensate(M12State s) {
            return s.step() == 2
                    ? StepResult.of(new M12State(3), new M12ApprovalEffect.CompensateTool(1), "comp")
                    : StepResult.disabled();
        }
    }

    // -------------------------------------------------------------------------
    // M13: Disabled/no-op shrinking caught by strict shrinking oracle
    // -------------------------------------------------------------------------

    @Test
    void mutationM13DisabledShrinkingCaughtByStrictOracle() {
        // Deterministically locate a fixed seed where LedgerRefundBuggySpec fails with originalFailingSteps > 3
        long fixedSeed = 42L;
        PropertyReport<LedgerState> shrunkReport = PropertyExplorer.explore(
                new LedgerRefundBuggySpec(),
                PropertyOptions.defaults().withSeed(fixedSeed).withShrinkOnFailure(true));

        if (shrunkReport.passed() || shrunkReport.originalFailingSteps() <= 3) {
            for (long candidateSeed = 1L; candidateSeed <= 100L; candidateSeed++) {
                PropertyReport<LedgerState> candidate = PropertyExplorer.explore(
                        new LedgerRefundBuggySpec(),
                        PropertyOptions.defaults().withSeed(candidateSeed).withShrinkOnFailure(true));
                if (!candidate.passed()
                        && candidate.originalFailingSteps() > 3
                        && candidate.shrunkFailingSteps() < candidate.originalFailingSteps()) {
                    fixedSeed = candidateSeed;
                    shrunkReport = candidate;
                    break;
                }
            }
        }

        assertThat(shrunkReport.passed()).isFalse();
        assertThat(shrunkReport.failure()).isNotNull();
        assertThat(shrunkReport.failure().kind()).isEqualTo(Violation.Kind.INVARIANT);
        assertThat(shrunkReport.originalFailingSteps())
                .as("Selected fixed seed %d must produce a multi-step failing trace (> 3 steps)", fixedSeed)
                .isGreaterThan(3);
        assertThat(shrunkReport.shrunkFailingSteps())
                .as("With shrinkOnFailure=true, ChoiceTape shrinker must strictly reduce step count")
                .isGreaterThanOrEqualTo(1)
                .isLessThan(shrunkReport.originalFailingSteps());
        assertThat(shrunkReport.replayToken()).startsWith("vw1_");

        // SABOTAGE M13: disable shrinking (shrinkOnFailure = false) with the exact same seed
        PropertyReport<LedgerState> unshrunkReport = PropertyExplorer.explore(
                new LedgerRefundBuggySpec(),
                PropertyOptions.defaults().withSeed(fixedSeed).withShrinkOnFailure(false));

        assertThat(unshrunkReport.passed()).isFalse();
        assertThat(unshrunkReport.failure()).isNotNull();
        assertThat(unshrunkReport.failure().kind()).isEqualTo(Violation.Kind.INVARIANT);
        assertThat(unshrunkReport.originalFailingSteps())
                .isEqualTo(shrunkReport.originalFailingSteps());
        assertThat(unshrunkReport.shrunkFailingSteps())
                .as("M13: With shrinking disabled, shrunkFailingSteps stays equal to originalFailingSteps "
                        + "(violating strict oracle shrunkFailingSteps < originalFailingSteps)")
                .isEqualTo(unshrunkReport.originalFailingSteps())
                .isGreaterThan(shrunkReport.shrunkFailingSteps());

        // Both tokens deterministically replay their respective shrunk vs. unshrunk step lengths
        PropertyReport<LedgerState> replayedShrunk =
                PropertyExplorer.replay(new LedgerRefundBuggySpec(), shrunkReport.replayToken());
        PropertyReport<LedgerState> replayedUnshrunk =
                PropertyExplorer.replay(new LedgerRefundBuggySpec(), unshrunkReport.replayToken());
        assertThat(replayedShrunk.passed()).isFalse();
        assertThat(replayedShrunk.shrunkFailingSteps()).isEqualTo(shrunkReport.shrunkFailingSteps());
        assertThat(replayedUnshrunk.passed()).isFalse();
        assertThat(replayedUnshrunk.shrunkFailingSteps()).isEqualTo(unshrunkReport.originalFailingSteps());
    }

    // -------------------------------------------------------------------------
    // M14: Custom forbidden framework leak caught by PurityRules builder
    // -------------------------------------------------------------------------

    @Test
    void mutationM14CustomForbiddenFrameworkLeakCaughtByPurityBuilder() {
        String leakPkg = "com.example.verified.purityfixtures.customleak";
        String frameworkPattern = "com.example.verified.purityfixtures.customframework..";

        // SABOTAGE M14: omitting .forbidPackages(...) lets the custom framework dependency slip past
        assertThatCode(() -> PurityRules.forPackage(leakPkg).check())
                .as("Omitting custom .forbidPackages(...) lets v2framework leak pass base rules")
                .doesNotThrowAnyException();

        // Guarded check: adding .forbidPackages("...v2framework..") kills the leak with AssertionError
        assertThatThrownBy(() -> PurityRules.forPackage(leakPkg)
                        .forbidPackages(frameworkPattern)
                        .check())
                .as("M14: PurityRules builder with custom .forbidPackages(...) must reject v2framework leak")
                .isInstanceOf(AssertionError.class)
                .hasMessageContaining("FakeFrameworkClient");
    }

    // -------------------------------------------------------------------------
    // M15: Subtle BigDecimal over-refund bug caught & deterministically replayed
    // -------------------------------------------------------------------------

    @Test
    void mutationM15LedgerOverRefundBugCaughtAndReplayed() {
        // Positive baseline: valid LedgerRefundSpec passes PropertyExplorer
        PropertyReport<LedgerState> validReport =
                PropertyExplorer.explore(new LedgerRefundSpec(), PropertyOptions.defaults());
        assertThat(validReport.passed()).isTrue();
        assertThat(validReport.failure()).isNull();
        assertThat(validReport.replayToken()).isNull();

        // SABOTAGE M15: LedgerRefundBuggySpec allows cumulative over-refund across multiple refunds
        PropertyReport<LedgerState> buggyReport =
                PropertyExplorer.explore(new LedgerRefundBuggySpec(), PropertyOptions.defaults());

        assertThat(buggyReport.passed())
                .as("M15: PropertyExplorer must catch cumulative BigDecimal over-refund bug")
                .isFalse();
        assertThat(buggyReport.failure()).isNotNull();
        assertThat(buggyReport.failure().kind()).isEqualTo(Violation.Kind.INVARIANT);
        assertThat(buggyReport.replayToken())
                .isNotNull()
                .startsWith("vw1_");

        assertThatThrownBy(buggyReport::assertPassed)
                .isInstanceOf(AssertionError.class)
                .hasMessageContaining(buggyReport.replayToken());

        // Deterministic replay reproduces exact same failure and confirms concrete over-refund state
        PropertyReport<LedgerState> replayed =
                PropertyExplorer.replay(new LedgerRefundBuggySpec(), buggyReport.replayToken());
        assertThat(replayed.passed()).isFalse();
        assertThat(replayed.failure()).isNotNull();
        assertThat(replayed.failure().kind()).isEqualTo(Violation.Kind.INVARIANT);
        assertThat(replayed.failure().propertyName())
                .isEqualTo(buggyReport.failure().propertyName());
        assertThat(replayed.shrunkFailingSteps()).isEqualTo(buggyReport.shrunkFailingSteps());
        assertThat(replayed.failure().prefix()).isNotNull();
        assertThat(replayed.failure().prefix().finalState()).isInstanceOf(LedgerState.class);

        LedgerState violatingFinal = (LedgerState) replayed.failure().prefix().finalState();
        assertThat(violatingFinal.totalRefunded().compareTo(violatingFinal.totalCharged()))
                .as("Replayed counterexample must exhibit concrete over-refund (totalRefunded > totalCharged)")
                .isGreaterThan(0);
        assertThat(violatingFinal.totalCharged()).isGreaterThan(BigDecimal.ZERO);
    }

    // -------------------------------------------------------------------------
    // M16: Parallel BFS edge drop / corrupted merge detected by SHA-256 fingerprint
    // -------------------------------------------------------------------------

    @Test
    void mutationM16ParallelBfsEdgeDropDetectedByFingerprint() {
        AgentActionSpec prodSpec = new AgentActionSpec();
        VerificationReport<ApprovalState> serialReport =
                JavaModelChecker.verify(prodSpec, VerificationOptions.defaults().withWorkers(1));
        VerificationReport<ApprovalState> parallelReport =
                JavaModelChecker.verify(prodSpec, VerificationOptions.defaults().withWorkers(4));

        assertThat(serialReport.passed()).isTrue();
        assertThat(parallelReport.passed()).isTrue();
        assertThat(serialReport.distinctStates()).isEqualTo(170);
        assertThat(parallelReport.distinctStates()).isEqualTo(170);
        assertThat(parallelReport.totalTransitions()).isEqualTo(serialReport.totalTransitions());
        assertThat(serialReport.graphFingerprint()).matches(SHA256_HEX);
        assertThat(parallelReport.graphFingerprint())
                .matches(SHA256_HEX)
                .isEqualTo(serialReport.graphFingerprint());

        // SABOTAGE M16: drop a single transition while preserving all 170 distinct states and passing invariants
        M16DroppedSingleEdgeSpec droppedEdgeSpec = new M16DroppedSingleEdgeSpec();
        VerificationReport<ApprovalState> droppedSerial =
                JavaModelChecker.verify(droppedEdgeSpec, VerificationOptions.defaults().withWorkers(1));
        VerificationReport<ApprovalState> droppedParallel =
                JavaModelChecker.verify(droppedEdgeSpec, VerificationOptions.defaults().withWorkers(4));

        assertThat(droppedSerial.passed()).isTrue();
        assertThat(droppedSerial.distinctStates())
                .as("Sabotaged graph preserves all 170 distinct states (so state-count alone would miss it)")
                .isEqualTo(170);
        assertThat(droppedSerial.totalTransitions())
                .as("Sabotaged graph drops exactly 1 transition")
                .isEqualTo(serialReport.totalTransitions() - 1);
        assertThat(droppedSerial.graphFingerprint())
                .matches(SHA256_HEX)
                .as("M16: Dropping even a single transition must alter the SHA-256 graphFingerprint()")
                .isNotEqualTo(serialReport.graphFingerprint());
        assertThat(droppedParallel.graphFingerprint())
                .isEqualTo(droppedSerial.graphFingerprint())
                .isNotEqualTo(parallelReport.graphFingerprint());
    }

    @VerifiedWorkflow(name = "AgentActionApproval")
    @LeadsTo(
            from = "abortPending",
            to = "abortSettled",
            description = "Once aborted in flight, workflow settles into Aborted or RolledBack")
    static final class M16DroppedSingleEdgeSpec {

        private final AgentActionSpec base = new AgentActionSpec();

        @InitialState
        public ApprovalState initialState() {
            return base.initialState();
        }

        @Action(idempotent = true)
        public StepResult<ApprovalState, ApprovalEffect> humanApprove(
                ApprovalState s, Reviewer reviewer, @Range(min = 1, max = 2) int planVersion) {
            return base.humanApprove(s, reviewer, planVersion);
        }

        @Action(idempotent = true)
        public StepResult<ApprovalState, ApprovalEffect> humanReject(
                ApprovalState s, Reviewer reviewer, @Range(min = 1, max = 2) int planVersion) {
            return base.humanReject(s, reviewer, planVersion);
        }

        // SABOTAGE M16: drops exactly 1 transition (Escalated, v=1, approvals={} --agentAmendPlan--> v=2)
        @Action
        public StepResult<ApprovalState, ApprovalEffect> agentAmendPlan(ApprovalState s) {
            if (s.phase() == WorkflowPhase.Escalated && s.version() == 1 && s.approvals().isEmpty()) {
                return StepResult.disabled();
            }
            return base.agentAmendPlan(s);
        }

        @Action(fair = true)
        public StepResult<ApprovalState, ApprovalEffect> escalationTimerFired(ApprovalState s) {
            return base.escalationTimerFired(s);
        }

        @Action(fair = true)
        public StepResult<ApprovalState, ApprovalEffect> expiryTimerFired(ApprovalState s) {
            return base.expiryTimerFired(s);
        }

        @Action(idempotent = true)
        public StepResult<ApprovalState, ApprovalEffect> operatorAbort(ApprovalState s) {
            return base.operatorAbort(s);
        }

        @Action(fair = true, fairGroup = "execute")
        public StepResult<ApprovalState, ApprovalEffect> toolSucceeded(ApprovalState s) {
            return base.toolSucceeded(s);
        }

        @Action(fair = true, fairGroup = "execute")
        public StepResult<ApprovalState, ApprovalEffect> toolFailedCleanly(ApprovalState s) {
            return base.toolFailedCleanly(s);
        }

        @Action(fair = true, fairGroup = "execute")
        public StepResult<ApprovalState, ApprovalEffect> toolTimedOutAfterApply(ApprovalState s) {
            return base.toolTimedOutAfterApply(s);
        }

        @Action(fair = true, fairGroup = "execute")
        public StepResult<ApprovalState, ApprovalEffect> toolTimedOutBeforeApply(ApprovalState s) {
            return base.toolTimedOutBeforeApply(s);
        }

        @Action(fair = true, fairGroup = "reconcile")
        public StepResult<ApprovalState, ApprovalEffect> probeConfirmedApplied(ApprovalState s) {
            return base.probeConfirmedApplied(s);
        }

        @Action(fair = true, fairGroup = "reconcile")
        public StepResult<ApprovalState, ApprovalEffect> probeConfirmedNotApplied(ApprovalState s) {
            return base.probeConfirmedNotApplied(s);
        }

        @Action(fair = true)
        public StepResult<ApprovalState, ApprovalEffect> compensationSucceeded(ApprovalState s) {
            return base.compensationSucceeded(s);
        }

        @Invariant("No execution without distinct quorum on current version")
        public boolean noExecutionWithoutCurrentQuorum(ApprovalState s) {
            return base.noExecutionWithoutCurrentQuorum(s);
        }

        @Invariant("Never re-enter Executing once external target is Applied")
        public boolean noDoubleExecution(ApprovalState s) {
            return base.noDoubleExecution(s);
        }

        @Invariant("Workflow state matches external target ground truth")
        public boolean externalConsistency(ApprovalState s) {
            return base.externalConsistency(s);
        }

        @Invariant("Completed state cannot have abortRequested=true")
        public boolean abortRespected(ApprovalState s) {
            return base.abortRespected(s);
        }

        @StepInvariant("Plan version never decreases")
        public boolean versionNeverDecreases(ApprovalState prev, ApprovalState next) {
            return base.versionNeverDecreases(prev, next);
        }

        @StepInvariant("External state never regresses from RolledBack")
        public boolean externalStateNeverRegressesFromRolledBack(ApprovalState prev, ApprovalState next) {
            return base.externalStateNeverRegressesFromRolledBack(prev, next);
        }

        @Absorbing("Terminal states are absorbing")
        public boolean isTerminal(ApprovalState s) {
            return base.isTerminal(s);
        }

        @Eventually("Workflow always reaches a valid terminal state")
        public boolean alwaysTerminates(ApprovalState s) {
            return base.alwaysTerminates(s);
        }

        @EventuallyAlways("Workflow eventually stabilizes in a terminal phase")
        public boolean eventuallyAlwaysTerminal(ApprovalState s) {
            return base.eventuallyAlwaysTerminal(s);
        }

        @StatePredicate("abortPending")
        public boolean abortPending(ApprovalState s) {
            return base.abortPending(s);
        }

        @StatePredicate("abortSettled")
        public boolean abortSettled(ApprovalState s) {
            return base.abortSettled(s);
        }
    }
}
