package io.verity4j.core;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.verity4j.core.annotation.Action;
import io.verity4j.core.annotation.InitialState;
import io.verity4j.core.annotation.Range;
import io.verity4j.core.annotation.VerifiedWorkflow;
import io.verity4j.core.effect.Effect;
import io.verity4j.core.effect.ObservedStep;
import io.verity4j.core.effect.StepResult;
import io.verity4j.core.engine.ConformanceOptions;
import io.verity4j.core.engine.JavaModelChecker;
import io.verity4j.core.engine.StateGraph;
import io.verity4j.core.engine.TraceConformanceVerifier;
import io.verity4j.core.engine.TraceConformanceVerifier.ConformanceResult;
import io.verity4j.core.engine.VerificationOptions;
import io.verity4j.core.engine.VerificationReport;
import java.util.List;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/**
 * Phase 2 RED test suite for {@link TraceConformanceVerifier} effect verification,
 * typed argument verification, {@link ConformanceOptions}, and actionable mismatch diagnostics
 * covering REQ-P2-001, REQ-P2-003, and REQ-P2-004.
 */
class TraceConformanceEffectsTest {

    enum Phase {
        IDLE,
        PREPARED,
        DISPATCHED,
        COMPLETED
    }

    enum Channel {
        EMAIL,
        SMS
    }

    record WorkflowState(Phase phase, int tier) {}

    sealed interface WorkflowEffect extends Effect permits
            WorkflowEffect.Reserve,
            WorkflowEffect.Notify,
            WorkflowEffect.Audit {

        record Reserve(int amount) implements WorkflowEffect {}

        record Notify(String channel) implements WorkflowEffect {}

        record Audit(String event) implements WorkflowEffect {}
    }

    /**
     * Spec exercising:
     * <ul>
     *   <li>Ordered multi-effect emission ({@code prepare}: [Reserve(10), Audit("prep")])</li>
     *   <li>Parallel edges with identical {@code (fromState, actionName, toState)} but different
     *       emitted effects ({@code dispatch(Channel)}: EMAIL -> [Notify("email")], SMS -> [Notify("sms")])</li>
     *   <li>Stuttering self-loops WITH effect ({@code heartbeat}) and WITHOUT effect ({@code silentPing})</li>
     *   <li>Zero-effect terminal transition ({@code finalizeTask})</li>
     *   <li>Edges differing strictly in typed arguments ({@code classify(int code)} where code 1 and 2
     *       emit distinct effects or share state/effects for arg-only distinction)</li>
     * </ul>
     */
    @VerifiedWorkflow(name = "EffectsConformanceSpec")
    static class EffectsConformanceSpec {

        @InitialState
        public WorkflowState initial() {
            return new WorkflowState(Phase.IDLE, 0);
        }

        @Action(name = "prepare")
        public StepResult<WorkflowState, WorkflowEffect> prepare(WorkflowState s) {
            if (s.phase() != Phase.IDLE) {
                return StepResult.disabled();
            }
            return StepResult.of(
                    new WorkflowState(Phase.PREPARED, 1),
                    List.of(
                            new WorkflowEffect.Reserve(10),
                            new WorkflowEffect.Audit("prep")),
                    "prepared with ordered effects");
        }

        @Action(name = "dispatch")
        public StepResult<WorkflowState, WorkflowEffect> dispatch(WorkflowState s, Channel channel) {
            if (s.phase() != Phase.PREPARED) {
                return StepResult.disabled();
            }
            String label = channel == Channel.EMAIL ? "email" : "sms";
            return StepResult.of(
                    new WorkflowState(Phase.DISPATCHED, s.tier()),
                    new WorkflowEffect.Notify(label),
                    "dispatched via " + label);
        }

        @Action(name = "heartbeat")
        public StepResult<WorkflowState, WorkflowEffect> heartbeat(WorkflowState s) {
            if (s.phase() != Phase.DISPATCHED) {
                return StepResult.disabled();
            }
            return StepResult.of(s, new WorkflowEffect.Audit("beat"), "stutter with effect");
        }

        @Action(name = "silentPing")
        public StepResult<WorkflowState, WorkflowEffect> silentPing(WorkflowState s) {
            if (s.phase() != Phase.DISPATCHED) {
                return StepResult.disabled();
            }
            return StepResult.noOp(s, "stutter without effect");
        }

        @Action(name = "classify")
        public StepResult<WorkflowState, WorkflowEffect> classify(
                WorkflowState s, @Range(min = 1, max = 2) int code) {
            if (s.phase() != Phase.IDLE) {
                return StepResult.disabled();
            }
            // Both code=1 and code=2 transition IDLE(0) -> PREPARED(code) with identical effect [Audit("classified")],
            // so strict() must distinguish arg=1 from arg=2, and arg=1 (Integer) from arg="1" (String).
            return StepResult.of(
                    new WorkflowState(Phase.PREPARED, code),
                    new WorkflowEffect.Audit("classified"),
                    "classified tier " + code);
        }

        @Action(name = "finalizeTask")
        public StepResult<WorkflowState, WorkflowEffect> finalizeTask(WorkflowState s) {
            if (s.phase() != Phase.DISPATCHED) {
                return StepResult.disabled();
            }
            return StepResult.of(new WorkflowState(Phase.COMPLETED, s.tier()), "completed cleanly");
        }
    }

    private static StateGraph<WorkflowState> graph;
    private static final WorkflowState INIT = new WorkflowState(Phase.IDLE, 0);
    private static final WorkflowState PREPARED_1 = new WorkflowState(Phase.PREPARED, 1);
    private static final WorkflowState PREPARED_2 = new WorkflowState(Phase.PREPARED, 2);
    private static final WorkflowState DISPATCHED_1 = new WorkflowState(Phase.DISPATCHED, 1);
    private static final WorkflowState COMPLETED_1 = new WorkflowState(Phase.COMPLETED, 1);

    @BeforeAll
    static void buildVerifiedGraph() {
        VerificationReport<WorkflowState> report = JavaModelChecker.verify(
                new EffectsConformanceSpec(),
                VerificationOptions.defaults().withCheckLiveness(false));
        assertThat(report.passed()).isTrue();
        graph = report.graph();
    }

    // -------------------------------------------------------------------------
    // REQ-P2-001 & REQ-P2-003: ConformanceOptions contract & null validation
    // -------------------------------------------------------------------------

    @Test
    void conformanceOptionsPresetsAndWithersWorkAsSpecified() {
        ConformanceOptions defaults = ConformanceOptions.defaults();
        assertThat(defaults.verifyEffects()).isTrue();
        assertThat(defaults.verifyArgs()).isFalse();

        ConformanceOptions strict = ConformanceOptions.strict();
        assertThat(strict.verifyEffects()).isTrue();
        assertThat(strict.verifyArgs()).isTrue();

        ConformanceOptions stateOnly = ConformanceOptions.stateOnly();
        assertThat(stateOnly.verifyEffects()).isFalse();
        assertThat(stateOnly.verifyArgs()).isFalse();

        ConformanceOptions toggledArgs = defaults.withVerifyArgs(true);
        assertThat(toggledArgs).isEqualTo(strict);
        assertThat(defaults.verifyArgs()).isFalse(); // original immutable

        ConformanceOptions toggledEffects = strict.withVerifyEffects(false);
        assertThat(toggledEffects.verifyEffects()).isFalse();
        assertThat(toggledEffects.verifyArgs()).isTrue();
        assertThat(strict.verifyEffects()).isTrue(); // original immutable

        assertThat(stateOnly.withVerifyEffects(true)).isEqualTo(defaults);
        assertThat(defaults.withVerifyEffects(false)).isEqualTo(stateOnly);
    }

    @Test
    void nullOptionsOrNullGraphThrowsIllegalArgumentException() {
        List<ObservedStep<WorkflowState>> emptySteps = List.of();

        assertThatThrownBy(() -> TraceConformanceVerifier.verify(graph, INIT, emptySteps, null))
                .isInstanceOf(IllegalArgumentException.class);

        assertThatThrownBy(() ->
                        TraceConformanceVerifier.verify(null, INIT, emptySteps, ConformanceOptions.defaults()))
                .isInstanceOf(IllegalArgumentException.class);
    }

    // -------------------------------------------------------------------------
    // REQ-P2-001: Default effect verification (positive + negative cases)
    // -------------------------------------------------------------------------

    @Test
    void defaultVerifyPassesWhenAllEffectsMatchInExactOrder() {
        List<ObservedStep<WorkflowState>> trace = List.of(
                ObservedStep.of(
                        "prepare",
                        PREPARED_1,
                        List.of(new WorkflowEffect.Reserve(10), new WorkflowEffect.Audit("prep"))),
                ObservedStep.of(
                        "dispatch",
                        List.of(Channel.EMAIL),
                        DISPATCHED_1,
                        List.of(new WorkflowEffect.Notify("email")),
                        "email"),
                ObservedStep.of(
                        "heartbeat",
                        DISPATCHED_1,
                        List.of(new WorkflowEffect.Audit("beat"))),
                ObservedStep.of("silentPing", DISPATCHED_1),
                ObservedStep.of("finalizeTask", COMPLETED_1));

        ConformanceResult viaDefaultOverload = TraceConformanceVerifier.verify(graph, INIT, trace);
        ConformanceResult viaExplicitDefaults =
                TraceConformanceVerifier.verify(graph, INIT, trace, ConformanceOptions.defaults());

        assertThat(viaDefaultOverload.valid())
                .as("Default verify must pass exact matching trace: %s", viaDefaultOverload.message())
                .isTrue();
        assertThat(viaDefaultOverload.validatedSteps()).isEqualTo(trace.size());
        assertThat(viaExplicitDefaults.valid()).isTrue();
        assertThat(viaExplicitDefaults.validatedSteps()).isEqualTo(trace.size());
    }

    @Test
    void defaultVerifyFailsWhenRequiredEffectIsMissing() {
        // Missing all effects on prepare
        List<ObservedStep<WorkflowState>> allMissing = List.of(
                ObservedStep.of("prepare", PREPARED_1, List.of()));
        ConformanceResult resAllMissing = TraceConformanceVerifier.verify(graph, INIT, allMissing);
        assertThat(resAllMissing.valid()).isFalse();
        assertThat(resAllMissing.validatedSteps()).isEqualTo(0);

        // Missing second effect on prepare (only [Reserve(10)] instead of [Reserve(10), Audit("prep")])
        List<ObservedStep<WorkflowState>> partiallyMissing = List.of(
                ObservedStep.of("prepare", PREPARED_1, List.of(new WorkflowEffect.Reserve(10))));
        ConformanceResult resPartial = TraceConformanceVerifier.verify(graph, INIT, partiallyMissing);
        assertThat(resPartial.valid()).isFalse();
        assertThat(resPartial.validatedSteps()).isEqualTo(0);
    }

    @Test
    void defaultVerifyFailsWhenSpuriousExtraEffectIsEmitted() {
        // Extra effect on prepare (3 effects instead of 2)
        List<ObservedStep<WorkflowState>> extraOnPrepare = List.of(
                ObservedStep.of(
                        "prepare",
                        PREPARED_1,
                        List.of(
                                new WorkflowEffect.Reserve(10),
                                new WorkflowEffect.Audit("prep"),
                                new WorkflowEffect.Audit("spurious"))));
        ConformanceResult resExtra = TraceConformanceVerifier.verify(graph, INIT, extraOnPrepare);
        assertThat(resExtra.valid()).isFalse();
        assertThat(resExtra.validatedSteps()).isEqualTo(0);

        // Spurious effect on zero-effect finalizeTask
        List<ObservedStep<WorkflowState>> spuriousOnNoEffect = List.of(
                ObservedStep.of(
                        "prepare",
                        PREPARED_1,
                        List.of(new WorkflowEffect.Reserve(10), new WorkflowEffect.Audit("prep"))),
                ObservedStep.of(
                        "dispatch",
                        DISPATCHED_1,
                        List.of(new WorkflowEffect.Notify("sms"))),
                ObservedStep.of(
                        "finalizeTask",
                        COMPLETED_1,
                        List.of(new WorkflowEffect.Audit("unexpected"))));
        ConformanceResult resSpurious = TraceConformanceVerifier.verify(graph, INIT, spuriousOnNoEffect);
        assertThat(resSpurious.valid()).isFalse();
        assertThat(resSpurious.validatedSteps()).isEqualTo(2);
    }

    @Test
    void defaultVerifyFailsWhenEffectPayloadDiffersOrOrderIsSwapped() {
        // Wrong payload: Reserve(99) instead of Reserve(10)
        List<ObservedStep<WorkflowState>> wrongPayload = List.of(
                ObservedStep.of(
                        "prepare",
                        PREPARED_1,
                        List.of(new WorkflowEffect.Reserve(99), new WorkflowEffect.Audit("prep"))));
        ConformanceResult resPayload = TraceConformanceVerifier.verify(graph, INIT, wrongPayload);
        assertThat(resPayload.valid()).isFalse();
        assertThat(resPayload.validatedSteps()).isEqualTo(0);

        // Swapped order: [Audit("prep"), Reserve(10)] instead of [Reserve(10), Audit("prep")]
        List<ObservedStep<WorkflowState>> swappedOrder = List.of(
                ObservedStep.of(
                        "prepare",
                        PREPARED_1,
                        List.of(new WorkflowEffect.Audit("prep"), new WorkflowEffect.Reserve(10))));
        ConformanceResult resSwapped = TraceConformanceVerifier.verify(graph, INIT, swappedOrder);
        assertThat(resSwapped.valid()).isFalse();
        assertThat(resSwapped.validatedSteps()).isEqualTo(0);
    }

    @Test
    void parallelEdgesWithSameStateAndActionDistinguishedByEmittedEffects() {
        ObservedStep<WorkflowState> prepStep = ObservedStep.of(
                "prepare",
                PREPARED_1,
                List.of(new WorkflowEffect.Reserve(10), new WorkflowEffect.Audit("prep")));

        // Branch 1: EMAIL effect matches parallel edge #1
        ConformanceResult emailRes = TraceConformanceVerifier.verify(
                graph,
                INIT,
                List.of(
                        prepStep,
                        ObservedStep.of("dispatch", DISPATCHED_1, List.of(new WorkflowEffect.Notify("email")))));
        assertThat(emailRes.valid()).isTrue();

        // Branch 2: SMS effect matches parallel edge #2
        ConformanceResult smsRes = TraceConformanceVerifier.verify(
                graph,
                INIT,
                List.of(
                        prepStep,
                        ObservedStep.of("dispatch", DISPATCHED_1, List.of(new WorkflowEffect.Notify("sms")))));
        assertThat(smsRes.valid()).isTrue();

        // Mismatch: PUSH effect matches neither parallel edge
        ConformanceResult pushRes = TraceConformanceVerifier.verify(
                graph,
                INIT,
                List.of(
                        prepStep,
                        ObservedStep.of("dispatch", DISPATCHED_1, List.of(new WorkflowEffect.Notify("push")))));
        assertThat(pushRes.valid()).isFalse();
        assertThat(pushRes.validatedSteps()).isEqualTo(1);
    }

    @Test
    void stutteringSelfLoopWithEffectVsWithoutEffect() {
        ObservedStep<WorkflowState> prepStep = ObservedStep.of(
                "prepare",
                PREPARED_1,
                List.of(new WorkflowEffect.Reserve(10), new WorkflowEffect.Audit("prep")));
        ObservedStep<WorkflowState> dispatchStep = ObservedStep.of(
                "dispatch",
                DISPATCHED_1,
                List.of(new WorkflowEffect.Notify("email")));

        // heartbeat requires [Audit("beat")] -> passes with effect, fails without effect
        ConformanceResult heartbeatValid = TraceConformanceVerifier.verify(
                graph,
                INIT,
                List.of(
                        prepStep,
                        dispatchStep,
                        ObservedStep.of("heartbeat", DISPATCHED_1, List.of(new WorkflowEffect.Audit("beat")))));
        assertThat(heartbeatValid.valid()).isTrue();

        List<ObservedStep<WorkflowState>> heartbeatMissingEffect = List.of(
                prepStep,
                dispatchStep,
                ObservedStep.of("heartbeat", DISPATCHED_1, List.of()));
        assertThat(TraceConformanceVerifier.verify(graph, INIT, heartbeatMissingEffect).valid()).isFalse();
        assertThat(TraceConformanceVerifier.verify(
                        graph, INIT, heartbeatMissingEffect, ConformanceOptions.stateOnly()).valid())
                .isTrue();

        // silentPing requires [] -> passes without effect, fails with spurious effect
        ConformanceResult silentValid = TraceConformanceVerifier.verify(
                graph,
                INIT,
                List.of(prepStep, dispatchStep, ObservedStep.of("silentPing", DISPATCHED_1, List.of())));
        assertThat(silentValid.valid()).isTrue();

        List<ObservedStep<WorkflowState>> silentSpuriousEffect = List.of(
                prepStep,
                dispatchStep,
                ObservedStep.of("silentPing", DISPATCHED_1, List.of(new WorkflowEffect.Audit("beat"))));
        assertThat(TraceConformanceVerifier.verify(graph, INIT, silentSpuriousEffect).valid()).isFalse();
        assertThat(TraceConformanceVerifier.verify(
                        graph, INIT, silentSpuriousEffect, ConformanceOptions.stateOnly()).valid())
                .isTrue();
    }

    @Test
    void antiVacuousControl_droppingOneEffectFailsDefaultsButPassesStateOnly() {
        List<ObservedStep<WorkflowState>> traceWithDroppedEffect = List.of(
                ObservedStep.of(
                        "prepare",
                        PREPARED_1,
                        List.of(new WorkflowEffect.Reserve(10), new WorkflowEffect.Audit("prep"))),
                // Effect dropped here (empty list instead of [Notify("email")])
                ObservedStep.of("dispatch", DISPATCHED_1, List.of()),
                ObservedStep.of("finalizeTask", COMPLETED_1));

        ConformanceResult defaultOverload = TraceConformanceVerifier.verify(graph, INIT, traceWithDroppedEffect);
        ConformanceResult explicitDefaults = TraceConformanceVerifier.verify(
                graph, INIT, traceWithDroppedEffect, ConformanceOptions.defaults());
        ConformanceResult stateOnly = TraceConformanceVerifier.verify(
                graph, INIT, traceWithDroppedEffect, ConformanceOptions.stateOnly());

        assertThat(defaultOverload.valid()).isFalse();
        assertThat(defaultOverload.validatedSteps()).isEqualTo(1);
        assertThat(explicitDefaults.valid()).isFalse();
        assertThat(explicitDefaults.validatedSteps()).isEqualTo(1);
        assertThat(stateOnly.valid())
                .as("stateOnly() must still accept trace when only effects are dropped: %s", stateOnly.message())
                .isTrue();
        assertThat(stateOnly.validatedSteps()).isEqualTo(traceWithDroppedEffect.size());
    }

    // -------------------------------------------------------------------------
    // REQ-P2-003: Exact typed argument verification under strict()
    // -------------------------------------------------------------------------

    @Test
    void strictModeEnforcesExactTypedArgumentsValueArityAndType() {
        // Positive control: exact typed args (Integer 1, Channel.EMAIL) pass strict()
        List<ObservedStep<WorkflowState>> validStrictTrace = List.of(
                ObservedStep.of(
                        "classify",
                        List.of(1),
                        PREPARED_1,
                        List.of(new WorkflowEffect.Audit("classified")),
                        "tier 1"),
                ObservedStep.of(
                        "dispatch",
                        List.of(Channel.EMAIL),
                        DISPATCHED_1,
                        List.of(new WorkflowEffect.Notify("email")),
                        "email"),
                ObservedStep.of("finalizeTask", List.of(), COMPLETED_1, List.of(), "done"));

        ConformanceResult validStrict =
                TraceConformanceVerifier.verify(graph, INIT, validStrictTrace, ConformanceOptions.strict());
        assertThat(validStrict.valid())
                .as("Exact typed args must pass strict(): %s", validStrict.message())
                .isTrue();

        // Negative 1: wrong arg value (Integer 2 when edge to PREPARED_1 requires Integer 1)
        List<ObservedStep<WorkflowState>> wrongArgValue = List.of(
                ObservedStep.of(
                        "classify",
                        List.of(2),
                        PREPARED_1,
                        List.of(new WorkflowEffect.Audit("classified")),
                        "wrong value"));
        assertThat(TraceConformanceVerifier.verify(graph, INIT, wrongArgValue, ConformanceOptions.strict()).valid())
                .isFalse();
        assertThat(TraceConformanceVerifier.verify(graph, INIT, wrongArgValue, ConformanceOptions.defaults()).valid())
                .isTrue();

        // Negative 2: wrong arg arity (empty args or extra arg when edge expects [1])
        List<ObservedStep<WorkflowState>> missingArg = List.of(
                ObservedStep.of(
                        "classify",
                        List.of(),
                        PREPARED_1,
                        List.of(new WorkflowEffect.Audit("classified")),
                        "missing arg"));
        List<ObservedStep<WorkflowState>> extraArg = List.of(
                ObservedStep.of(
                        "classify",
                        List.of(1, 2),
                        PREPARED_1,
                        List.of(new WorkflowEffect.Audit("classified")),
                        "extra arg"));
        assertThat(TraceConformanceVerifier.verify(graph, INIT, missingArg, ConformanceOptions.strict()).valid())
                .isFalse();
        assertThat(TraceConformanceVerifier.verify(graph, INIT, extraArg, ConformanceOptions.strict()).valid())
                .isFalse();
        assertThat(TraceConformanceVerifier.verify(graph, INIT, missingArg, ConformanceOptions.defaults()).valid())
                .isTrue();
        assertThat(TraceConformanceVerifier.verify(graph, INIT, extraArg, ConformanceOptions.defaults()).valid())
                .isTrue();

        // Negative 3: wrong arg type (String "1" vs Integer 1; String "EMAIL" vs Channel.EMAIL)
        List<ObservedStep<WorkflowState>> wrongArgTypeIntVsString = List.of(
                ObservedStep.of(
                        "classify",
                        List.of("1"),
                        PREPARED_1,
                        List.of(new WorkflowEffect.Audit("classified")),
                        "string instead of int"));
        assertThat(TraceConformanceVerifier.verify(
                        graph, INIT, wrongArgTypeIntVsString, ConformanceOptions.strict()).valid())
                .isFalse();
        assertThat(TraceConformanceVerifier.verify(
                        graph, INIT, wrongArgTypeIntVsString, ConformanceOptions.defaults()).valid())
                .isTrue();

        List<ObservedStep<WorkflowState>> wrongArgTypeEnumVsString = List.of(
                ObservedStep.of(
                        "classify",
                        List.of(1),
                        PREPARED_1,
                        List.of(new WorkflowEffect.Audit("classified")),
                        "ok"),
                ObservedStep.of(
                        "dispatch",
                        List.of("EMAIL"),
                        DISPATCHED_1,
                        List.of(new WorkflowEffect.Notify("email")),
                        "string instead of enum"));
        ConformanceResult enumTypeMismatch = TraceConformanceVerifier.verify(
                graph, INIT, wrongArgTypeEnumVsString, ConformanceOptions.strict());
        assertThat(enumTypeMismatch.valid()).isFalse();
        assertThat(enumTypeMismatch.validatedSteps()).isEqualTo(1);
        assertThat(TraceConformanceVerifier.verify(
                        graph, INIT, wrongArgTypeEnumVsString, ConformanceOptions.defaults()).valid())
                .isTrue();

        // Combination: verifyEffects=false, verifyArgs=true checks args without checking effects
        ConformanceOptions argsOnly = ConformanceOptions.stateOnly().withVerifyArgs(true);
        List<ObservedStep<WorkflowState>> droppedEffectRightArg = List.of(
                ObservedStep.of("classify", List.of(2), PREPARED_2, List.of(), "right arg, no effect"));
        List<ObservedStep<WorkflowState>> droppedEffectWrongArg = List.of(
                ObservedStep.of("classify", List.of(1), PREPARED_2, List.of(), "wrong arg, no effect"));
        assertThat(TraceConformanceVerifier.verify(graph, INIT, droppedEffectRightArg, argsOnly).valid()).isTrue();
        assertThat(TraceConformanceVerifier.verify(graph, INIT, droppedEffectWrongArg, argsOnly).valid()).isFalse();
    }

    // -------------------------------------------------------------------------
    // REQ-P2-004: Actionable mismatch diagnostics
    // -------------------------------------------------------------------------

    @Test
    void diagnosticsReportStepIndexActionExpectedAndObservedEffectsForSingleAndMultiCandidates() {
        ObservedStep<WorkflowState> validPrepare = ObservedStep.of(
                "prepare",
                PREPARED_1,
                List.of(new WorkflowEffect.Reserve(10), new WorkflowEffect.Audit("prep")));

        // 1. Single candidate edge (non-empty expected vs different observed)
        WorkflowEffect wrongObserved = new WorkflowEffect.Reserve(999);
        ConformanceResult singleMismatch = TraceConformanceVerifier.verify(
                graph,
                INIT,
                List.of(ObservedStep.of("prepare", PREPARED_1, List.of(wrongObserved))));
        assertThat(singleMismatch.valid()).isFalse();
        assertThat(singleMismatch.validatedSteps()).isEqualTo(0);
        assertThat(singleMismatch.message())
                .contains("Step 0")
                .contains("prepare")
                .contains(new WorkflowEffect.Reserve(10).toString())
                .contains(new WorkflowEffect.Audit("prep").toString())
                .contains(wrongObserved.toString());

        // 2. Multi-candidate parallel edges (dispatch has both Notify("email") and Notify("sms"))
        WorkflowEffect observedPush = new WorkflowEffect.Notify("push");
        ConformanceResult multiMismatch = TraceConformanceVerifier.verify(
                graph,
                INIT,
                List.of(
                        validPrepare,
                        ObservedStep.of("dispatch", DISPATCHED_1, List.of(observedPush))));
        assertThat(multiMismatch.valid()).isFalse();
        assertThat(multiMismatch.validatedSteps()).isEqualTo(1);
        assertThat(multiMismatch.message())
                .contains("Step 1")
                .contains("dispatch")
                .contains(new WorkflowEffect.Notify("email").toString())
                .contains(new WorkflowEffect.Notify("sms").toString())
                .contains(observedPush.toString());

        // 3. Expected non-empty, observed empty []
        ConformanceResult emptyObserved = TraceConformanceVerifier.verify(
                graph,
                INIT,
                List.of(
                        validPrepare,
                        ObservedStep.of("dispatch", DISPATCHED_1, List.of())));
        assertThat(emptyObserved.valid()).isFalse();
        assertThat(emptyObserved.validatedSteps()).isEqualTo(1);
        assertThat(emptyObserved.message())
                .contains("Step 1")
                .contains("dispatch")
                .contains(new WorkflowEffect.Notify("email").toString())
                .contains("[]");

        // 4. Expected empty [], observed non-empty
        WorkflowEffect spurious = new WorkflowEffect.Audit("spurious");
        ConformanceResult emptyExpected = TraceConformanceVerifier.verify(
                graph,
                INIT,
                List.of(
                        validPrepare,
                        ObservedStep.of("dispatch", DISPATCHED_1, List.of(new WorkflowEffect.Notify("email"))),
                        ObservedStep.of("finalizeTask", COMPLETED_1, List.of(spurious))));
        assertThat(emptyExpected.valid()).isFalse();
        assertThat(emptyExpected.validatedSteps()).isEqualTo(2);
        assertThat(emptyExpected.message())
                .contains("Step 2")
                .contains("finalizeTask")
                .contains("[]")
                .contains(spurious.toString());
    }

    @Test
    void diagnosticsReportStepIndexActionExpectedAndObservedArgsOnStrictArgMismatch() {
        List<ObservedStep<WorkflowState>> traceWithWrongArg = List.of(
                ObservedStep.of(
                        "classify",
                        List.of(1),
                        PREPARED_1,
                        List.of(new WorkflowEffect.Audit("classified")),
                        "ok"),
                ObservedStep.of(
                        "dispatch",
                        List.of(Channel.SMS), // mismatched with Notify("email")!
                        DISPATCHED_1,
                        List.of(new WorkflowEffect.Notify("email")),
                        "arg/effect mismatch"));

        ConformanceResult res = TraceConformanceVerifier.verify(
                graph, INIT, traceWithWrongArg, ConformanceOptions.strict());
        assertThat(res.valid()).isFalse();
        assertThat(res.validatedSteps()).isEqualTo(1);
        assertThat(res.message())
                .contains("Step 1")
                .contains("dispatch")
                .contains(Channel.EMAIL.toString())
                .contains(Channel.SMS.toString());

        // Single candidate edge with wrong arg value on step 0
        List<ObservedStep<WorkflowState>> wrongClassifyArg = List.of(
                ObservedStep.of(
                        "classify",
                        List.of(99),
                        PREPARED_1,
                        List.of(new WorkflowEffect.Audit("classified")),
                        "bad arg"));
        ConformanceResult resArg = TraceConformanceVerifier.verify(
                graph, INIT, wrongClassifyArg, ConformanceOptions.strict());
        assertThat(resArg.valid()).isFalse();
        assertThat(resArg.validatedSteps()).isEqualTo(0);
        assertThat(resArg.message())
                .contains("Step 0")
                .contains("classify")
                .contains("[1]")
                .contains("[99]");
    }
}
