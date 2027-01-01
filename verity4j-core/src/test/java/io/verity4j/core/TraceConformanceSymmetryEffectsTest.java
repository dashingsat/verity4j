package io.verity4j.core;

import static org.assertj.core.api.Assertions.assertThat;

import io.verity4j.core.annotation.Action;
import io.verity4j.core.annotation.InitialState;
import io.verity4j.core.annotation.Symmetric;
import io.verity4j.core.annotation.VerifiedWorkflow;
import io.verity4j.core.effect.Effect;
import io.verity4j.core.effect.ObservedStep;
import io.verity4j.core.effect.StepResult;
import io.verity4j.core.engine.ConformanceOptions;
import io.verity4j.core.engine.JavaModelChecker;
import io.verity4j.core.engine.StateGraph;
import io.verity4j.core.engine.TraceConformanceVerifier;
import io.verity4j.core.engine.TraceConformanceVerifier.ConformanceResult;
import io.verity4j.core.engine.TransitionEdge;
import io.verity4j.core.engine.VerificationOptions;
import io.verity4j.core.engine.VerificationReport;
import java.lang.reflect.RecordComponent;
import java.util.Arrays;
import java.util.List;
import java.util.Set;
import java.util.regex.Pattern;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/**
 * Phase 2 RED test suite for joint symmetry-aware effect and argument verification
 * covering REQ-P2-002 (including anti-vacuous symmetry reduction control, public ABI
 * preservation on {@link TransitionEdge} / {@link StateGraph#fingerprint()}, and all 4
 * adversarial actor-split / permutation-drift / nested-effect traps).
 */
class TraceConformanceSymmetryEffectsTest {

    private static final Pattern SHA256_HEX = Pattern.compile("^[0-9a-f]{64}$");

    enum Actor {
        @Symmetric(group = "actors")
        ALICE,
        @Symmetric(group = "actors")
        BOB,
        @Symmetric(group = "actors")
        CHARLIE
    }

    enum TaskPhase {
        OPEN,
        ASSIGNED,
        REVIEWING,
        DONE
    }

    record TaskState(TaskPhase phase, Actor owner, Actor reviewer) {}

    record AuditMeta(Actor primary, List<Actor> watchers) {}

    sealed interface TaskEffect extends Effect permits
            TaskEffect.Notify,
            TaskEffect.DispatchReview,
            TaskEffect.CompleteAudit {

        record Notify(Actor recipient) implements TaskEffect {}

        record DispatchReview(Actor owner, Actor reviewer, AuditMeta meta) implements TaskEffect {}

        record CompleteAudit(Actor owner, Set<Actor> participants) implements TaskEffect {}
    }

    @VerifiedWorkflow(name = "SymmetricTaskWorkflow")
    static class SymmetricTaskSpec {

        @InitialState
        public TaskState initial() {
            return new TaskState(TaskPhase.OPEN, null, null);
        }

        @Action(name = "assign")
        public StepResult<TaskState, TaskEffect> assign(TaskState s, Actor actor) {
            if (s.phase() != TaskPhase.OPEN) {
                return StepResult.disabled();
            }
            return StepResult.of(
                    new TaskState(TaskPhase.ASSIGNED, actor, null),
                    new TaskEffect.Notify(actor),
                    "assigned to " + actor);
        }

        @Action(name = "requestReview")
        public StepResult<TaskState, TaskEffect> requestReview(TaskState s, Actor reviewer) {
            if (s.phase() != TaskPhase.ASSIGNED || reviewer == s.owner()) {
                return StepResult.disabled();
            }
            AuditMeta meta = new AuditMeta(reviewer, List.of(s.owner(), reviewer));
            return StepResult.of(
                    new TaskState(TaskPhase.REVIEWING, s.owner(), reviewer),
                    new TaskEffect.DispatchReview(s.owner(), reviewer, meta),
                    "review requested from " + reviewer);
        }

        @Action(name = "complete")
        public StepResult<TaskState, TaskEffect> complete(TaskState s) {
            if (s.phase() != TaskPhase.REVIEWING) {
                return StepResult.disabled();
            }
            return StepResult.of(
                    new TaskState(TaskPhase.DONE, s.owner(), s.reviewer()),
                    new TaskEffect.CompleteAudit(s.owner(), Set.of(s.owner(), s.reviewer())),
                    "completed");
        }

        @Action(name = "fastTrackFinish")
        public StepResult<TaskState, TaskEffect> fastTrackFinish(TaskState s) {
            if (s.phase() != TaskPhase.ASSIGNED) {
                return StepResult.disabled();
            }
            return StepResult.of(
                    new TaskState(TaskPhase.DONE, s.owner(), null),
                    new TaskEffect.Notify(s.owner()),
                    "fast-tracked by " + s.owner());
        }
    }

    private static StateGraph<TaskState> symGraph;
    private static StateGraph<TaskState> unreducedGraph;
    private static final TaskState INIT = new TaskState(TaskPhase.OPEN, null, null);

    @BeforeAll
    static void buildGraphs() {
        VerificationReport<TaskState> symReport = JavaModelChecker.verify(
                new SymmetricTaskSpec(),
                VerificationOptions.defaults()
                        .withSymmetryReduction(true)
                        .withCheckLiveness(false));
        assertThat(symReport.passed()).isTrue();
        symGraph = symReport.graph();

        VerificationReport<TaskState> unreducedReport = JavaModelChecker.verify(
                new SymmetricTaskSpec(),
                VerificationOptions.defaults()
                        .withSymmetryReduction(false)
                        .withCheckLiveness(false));
        assertThat(unreducedReport.passed()).isTrue();
        unreducedGraph = unreducedReport.graph();
    }

    @Test
    void antiVacuousControl_symmetryReductionCollapsesStatesAndPreservesPublicAbi() {
        // Prove symmetry reduction genuinely collapsed the state space (5 vs 19)
        assertThat(symGraph.canonicalizer()).isNotNull();
        assertThat(symGraph.canonicalizer().hasSymmetry()).isTrue();
        assertThat(symGraph.distinctStates())
                .as("Symmetry-reduced StateGraph must have strictly fewer states than unreduced graph")
                .isLessThan(unreducedGraph.distinctStates());

        // REQ-P2-002: TransitionEdge public 10-arg record signature must remain unchanged
        assertThat(TransitionEdge.class.isRecord()).isTrue();
        List<String> componentNames = Arrays.stream(TransitionEdge.class.getRecordComponents())
                .map(RecordComponent::getName)
                .toList();
        assertThat(componentNames).containsExactly(
                "fromId",
                "toId",
                "fromState",
                "toState",
                "actionName",
                "args",
                "fairGroup",
                "effects",
                "note",
                "fairness");

        // StateGraph.fingerprint() remains a deterministic 64-char hex SHA-256
        String fp1 = symGraph.fingerprint();
        String fp2 = JavaModelChecker.<TaskState>verify(
                        new SymmetricTaskSpec(),
                        VerificationOptions.defaults()
                                .withSymmetryReduction(true)
                                .withCheckLiveness(false))
                .graph()
                .fingerprint();
        assertThat(fp1).matches(SHA256_HEX).isEqualTo(fp2);
    }

    @Test
    void validSymmetricActorRenamingAcrossMultiStepTracePassesDefaultsAndStrict() {
        // Non-canonical actor renaming: owner=CHARLIE, reviewer=BOB (with nested AuditMeta & Set<Actor>)
        List<ObservedStep<TaskState>> charlieBobTrace = List.of(
                ObservedStep.of(
                        "assign",
                        List.of(Actor.CHARLIE),
                        new TaskState(TaskPhase.ASSIGNED, Actor.CHARLIE, null),
                        List.of(new TaskEffect.Notify(Actor.CHARLIE)),
                        "assign charlie"),
                ObservedStep.of(
                        "requestReview",
                        List.of(Actor.BOB),
                        new TaskState(TaskPhase.REVIEWING, Actor.CHARLIE, Actor.BOB),
                        List.of(new TaskEffect.DispatchReview(
                                Actor.CHARLIE,
                                Actor.BOB,
                                new AuditMeta(Actor.BOB, List.of(Actor.CHARLIE, Actor.BOB)))),
                        "review bob"),
                ObservedStep.of(
                        "complete",
                        List.of(),
                        new TaskState(TaskPhase.DONE, Actor.CHARLIE, Actor.BOB),
                        List.of(new TaskEffect.CompleteAudit(
                                Actor.CHARLIE, Set.of(Actor.CHARLIE, Actor.BOB))),
                        "done"));

        ConformanceResult defaultsRes = TraceConformanceVerifier.verify(
                symGraph, INIT, charlieBobTrace, ConformanceOptions.defaults());
        ConformanceResult strictRes = TraceConformanceVerifier.verify(
                symGraph, INIT, charlieBobTrace, ConformanceOptions.strict());

        assertThat(defaultsRes.valid())
                .as("Valid symmetric renaming must pass defaults(): %s", defaultsRes.message())
                .isTrue();
        assertThat(defaultsRes.validatedSteps()).isEqualTo(3);

        assertThat(strictRes.valid())
                .as("Valid symmetric renaming must pass strict(): %s", strictRes.message())
                .isTrue();
        assertThat(strictRes.validatedSteps()).isEqualTo(3);

        // Second non-canonical permutation: owner=BOB, reviewer=ALICE (3-cycle renaming)
        List<ObservedStep<TaskState>> bobAliceTrace = List.of(
                ObservedStep.of(
                        "assign",
                        List.of(Actor.BOB),
                        new TaskState(TaskPhase.ASSIGNED, Actor.BOB, null),
                        List.of(new TaskEffect.Notify(Actor.BOB)),
                        "assign bob"),
                ObservedStep.of(
                        "requestReview",
                        List.of(Actor.ALICE),
                        new TaskState(TaskPhase.REVIEWING, Actor.BOB, Actor.ALICE),
                        List.of(new TaskEffect.DispatchReview(
                                Actor.BOB,
                                Actor.ALICE,
                                new AuditMeta(Actor.ALICE, List.of(Actor.BOB, Actor.ALICE)))),
                        "review alice"),
                ObservedStep.of(
                        "complete",
                        List.of(),
                        new TaskState(TaskPhase.DONE, Actor.BOB, Actor.ALICE),
                        List.of(new TaskEffect.CompleteAudit(
                                Actor.BOB, Set.of(Actor.BOB, Actor.ALICE))),
                        "done"));

        assertThat(TraceConformanceVerifier.verify(
                        symGraph, INIT, bobAliceTrace, ConformanceOptions.defaults()).valid())
                .isTrue();
        assertThat(TraceConformanceVerifier.verify(
                        symGraph, INIT, bobAliceTrace, ConformanceOptions.strict()).valid())
                .isTrue();
    }

    @Test
    void trap1_stateEffectActorSplitMustFail() {
        // State says Assigned(ALICE) but emitted effect says Notify(BOB)!
        // Independent canonicalization of state and effect would falsely map both to ALICE.
        List<ObservedStep<TaskState>> splitTrace = List.of(
                ObservedStep.of(
                        "assign",
                        List.of(Actor.ALICE),
                        new TaskState(TaskPhase.ASSIGNED, Actor.ALICE, null),
                        List.of(new TaskEffect.Notify(Actor.BOB)),
                        "state-effect split"));

        ConformanceResult defaultsRes = TraceConformanceVerifier.verify(
                symGraph, INIT, splitTrace, ConformanceOptions.defaults());
        ConformanceResult strictRes = TraceConformanceVerifier.verify(
                symGraph, INIT, splitTrace, ConformanceOptions.strict());
        ConformanceResult stateOnlyRes = TraceConformanceVerifier.verify(
                symGraph, INIT, splitTrace, ConformanceOptions.stateOnly());

        assertThat(defaultsRes.valid())
                .as("State-effect actor split Assigned(ALICE) + Notify(BOB) MUST fail defaults()")
                .isFalse();
        assertThat(defaultsRes.validatedSteps()).isEqualTo(0);

        assertThat(strictRes.valid())
                .as("State-effect actor split Assigned(ALICE) + Notify(BOB) MUST fail strict()")
                .isFalse();

        // Anti-vacuous control: stateOnly() ignores effects so state transition itself is valid
        assertThat(stateOnlyRes.valid()).isTrue();
    }

    @Test
    void trap2_stateArgActorSplitMustFailUnderStrict() {
        // State and effect consistently say ALICE, but raw arg says BOB!
        List<ObservedStep<TaskState>> argSplitTrace = List.of(
                ObservedStep.of(
                        "assign",
                        List.of(Actor.BOB),
                        new TaskState(TaskPhase.ASSIGNED, Actor.ALICE, null),
                        List.of(new TaskEffect.Notify(Actor.ALICE)),
                        "state-arg split"));

        ConformanceResult strictRes = TraceConformanceVerifier.verify(
                symGraph, INIT, argSplitTrace, ConformanceOptions.strict());
        ConformanceResult defaultsRes = TraceConformanceVerifier.verify(
                symGraph, INIT, argSplitTrace, ConformanceOptions.defaults());

        assertThat(strictRes.valid())
                .as("State-arg actor split Assigned(ALICE) with arg BOB MUST fail strict()")
                .isFalse();
        assertThat(strictRes.validatedSteps()).isEqualTo(0);

        // Under defaults() (verifyArgs=false), state and effect are jointly consistent (ALICE/ALICE)
        assertThat(defaultsRes.valid()).isTrue();
    }

    @Test
    void trap3_crossStepPermutationDriftMustFail() {
        // Step 0 assigns CHARLIE -> Assigned(CHARLIE, null) with Notify(CHARLIE).
        // Step 1 calls fastTrackFinish: spec requires same owner as rawPrevState (CHARLIE),
        // but trace drifts to Done(BOB, null) with Notify(BOB)!
        List<ObservedStep<TaskState>> driftedTrace = List.of(
                ObservedStep.of(
                        "assign",
                        List.of(Actor.CHARLIE),
                        new TaskState(TaskPhase.ASSIGNED, Actor.CHARLIE, null),
                        List.of(new TaskEffect.Notify(Actor.CHARLIE)),
                        "assign charlie"),
                ObservedStep.of(
                        "fastTrackFinish",
                        List.of(),
                        new TaskState(TaskPhase.DONE, Actor.BOB, null),
                        List.of(new TaskEffect.Notify(Actor.BOB)),
                        "drifted to bob"));

        // Positive control: staying with CHARLIE passes!
        List<ObservedStep<TaskState>> consistentTrace = List.of(
                driftedTrace.get(0),
                ObservedStep.of(
                        "fastTrackFinish",
                        List.of(),
                        new TaskState(TaskPhase.DONE, Actor.CHARLIE, null),
                        List.of(new TaskEffect.Notify(Actor.CHARLIE)),
                        "consistent charlie"));
        assertThat(TraceConformanceVerifier.verify(
                        symGraph, INIT, consistentTrace, ConformanceOptions.strict()).valid())
                .isTrue();

        // Cross-step permutation drift MUST fail at step 1 under defaults(), strict(), AND stateOnly()
        ConformanceResult defaultsRes = TraceConformanceVerifier.verify(
                symGraph, INIT, driftedTrace, ConformanceOptions.defaults());
        ConformanceResult strictRes = TraceConformanceVerifier.verify(
                symGraph, INIT, driftedTrace, ConformanceOptions.strict());
        ConformanceResult stateOnlyRes = TraceConformanceVerifier.verify(
                symGraph, INIT, driftedTrace, ConformanceOptions.stateOnly());

        assertThat(defaultsRes.valid())
                .as("Cross-step permutation drift (CHARLIE -> BOB) MUST fail defaults()")
                .isFalse();
        assertThat(defaultsRes.validatedSteps()).isEqualTo(1);

        assertThat(strictRes.valid())
                .as("Cross-step permutation drift (CHARLIE -> BOB) MUST fail strict()")
                .isFalse();
        assertThat(strictRes.validatedSteps()).isEqualTo(1);

        assertThat(stateOnlyRes.valid())
                .as("Cross-step permutation drift (CHARLIE -> BOB) MUST fail even stateOnly()")
                .isFalse();
        assertThat(stateOnlyRes.validatedSteps()).isEqualTo(1);
    }

    @Test
    void trap4_nestedSymmetricActorMismatchInsideEffectRecordListAndSetMustFail() {
        ObservedStep<TaskState> assignCharlie = ObservedStep.of(
                "assign",
                List.of(Actor.CHARLIE),
                new TaskState(TaskPhase.ASSIGNED, Actor.CHARLIE, null),
                List.of(new TaskEffect.Notify(Actor.CHARLIE)),
                "assign charlie");

        // 1. Corrupted nested record field AuditMeta.primary (ALICE instead of BOB)
        List<ObservedStep<TaskState>> wrongNestedRecordField = List.of(
                assignCharlie,
                ObservedStep.of(
                        "requestReview",
                        List.of(Actor.BOB),
                        new TaskState(TaskPhase.REVIEWING, Actor.CHARLIE, Actor.BOB),
                        List.of(new TaskEffect.DispatchReview(
                                Actor.CHARLIE,
                                Actor.BOB,
                                new AuditMeta(Actor.ALICE, List.of(Actor.CHARLIE, Actor.BOB)))),
                        "wrong nested primary"));
        assertThat(TraceConformanceVerifier.verify(
                        symGraph, INIT, wrongNestedRecordField, ConformanceOptions.defaults()).valid())
                .as("Nested record field mismatch (ALICE instead of BOB) MUST fail")
                .isFalse();
        assertThat(TraceConformanceVerifier.verify(
                        symGraph, INIT, wrongNestedRecordField, ConformanceOptions.strict()).valid())
                .isFalse();

        // 2. Corrupted nested List<Actor> element (watchers=[CHARLIE, ALICE] instead of [CHARLIE, BOB])
        List<ObservedStep<TaskState>> wrongNestedListElement = List.of(
                assignCharlie,
                ObservedStep.of(
                        "requestReview",
                        List.of(Actor.BOB),
                        new TaskState(TaskPhase.REVIEWING, Actor.CHARLIE, Actor.BOB),
                        List.of(new TaskEffect.DispatchReview(
                                Actor.CHARLIE,
                                Actor.BOB,
                                new AuditMeta(Actor.BOB, List.of(Actor.CHARLIE, Actor.ALICE)))),
                        "wrong nested list elem"));
        assertThat(TraceConformanceVerifier.verify(
                        symGraph, INIT, wrongNestedListElement, ConformanceOptions.defaults()).valid())
                .as("Nested list element mismatch MUST fail")
                .isFalse();

        // 3. Swapped nested List<Actor> order (watchers=[BOB, CHARLIE] instead of [CHARLIE, BOB])
        List<ObservedStep<TaskState>> swappedNestedListOrder = List.of(
                assignCharlie,
                ObservedStep.of(
                        "requestReview",
                        List.of(Actor.BOB),
                        new TaskState(TaskPhase.REVIEWING, Actor.CHARLIE, Actor.BOB),
                        List.of(new TaskEffect.DispatchReview(
                                Actor.CHARLIE,
                                Actor.BOB,
                                new AuditMeta(Actor.BOB, List.of(Actor.BOB, Actor.CHARLIE)))),
                        "swapped nested list order"));
        assertThat(TraceConformanceVerifier.verify(
                        symGraph, INIT, swappedNestedListOrder, ConformanceOptions.defaults()).valid())
                .as("Swapped order inside nested List<Actor> MUST fail")
                .isFalse();

        // 4. Corrupted nested Set<Actor> in CompleteAudit (Set.of(CHARLIE, ALICE) instead of Set.of(CHARLIE, BOB))
        ObservedStep<TaskState> validReview = ObservedStep.of(
                "requestReview",
                List.of(Actor.BOB),
                new TaskState(TaskPhase.REVIEWING, Actor.CHARLIE, Actor.BOB),
                List.of(new TaskEffect.DispatchReview(
                        Actor.CHARLIE,
                        Actor.BOB,
                        new AuditMeta(Actor.BOB, List.of(Actor.CHARLIE, Actor.BOB)))),
                "valid review");
        List<ObservedStep<TaskState>> wrongNestedSet = List.of(
                assignCharlie,
                validReview,
                ObservedStep.of(
                        "complete",
                        List.of(),
                        new TaskState(TaskPhase.DONE, Actor.CHARLIE, Actor.BOB),
                        List.of(new TaskEffect.CompleteAudit(
                                Actor.CHARLIE, Set.of(Actor.CHARLIE, Actor.ALICE))),
                        "wrong nested set"));
        ConformanceResult nestedSetRes = TraceConformanceVerifier.verify(
                symGraph, INIT, wrongNestedSet, ConformanceOptions.defaults());
        assertThat(nestedSetRes.valid())
                .as("Nested Set<Actor> mismatch inside CompleteAudit MUST fail")
                .isFalse();
        assertThat(nestedSetRes.validatedSteps()).isEqualTo(2);
    }
}
