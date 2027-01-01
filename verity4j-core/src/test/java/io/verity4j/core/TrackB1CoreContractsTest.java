package io.verity4j.core;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.verity4j.core.annotation.Action;
import io.verity4j.core.annotation.InitialState;
import io.verity4j.core.annotation.Invariant;
import io.verity4j.core.annotation.Range;
import io.verity4j.core.annotation.Symmetric;
import io.verity4j.core.annotation.VerifiedWorkflow;
import io.verity4j.core.effect.Effect;
import io.verity4j.core.effect.Outcome;
import io.verity4j.core.effect.StepResult;
import io.verity4j.core.engine.JavaModelChecker;
import io.verity4j.core.engine.VerificationOptions;
import io.verity4j.core.engine.VerificationReport;
import io.verity4j.core.property.PropertyExplorer;
import io.verity4j.core.property.PropertyOptions;
import io.verity4j.core.property.PropertyReport;
import io.verity4j.core.purity.PurityRules;
import java.lang.reflect.Constructor;
import java.lang.reflect.Method;
import java.lang.reflect.RecordComponent;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;

/**
 * Independent Red-Phase tests for Phase B1 core contracts:
 * REQ-B1-01 through REQ-B1-05.
 */
class TrackB1CoreContractsTest {

    private static final Pattern SHA256_HEX = Pattern.compile("^[0-9a-f]{64}$");
    private static final String FIXTURES_ROOT = "io.verity4j.core.purity.fixtures.";

    // =========================================================================
    // REQ-B1-01: Oracle-Free Outcome.AmbiguousTimeout
    // =========================================================================

    private static String matchOutcomeExhaustively(Outcome<String, Integer> outcome) {
        return switch (outcome) {
            case Outcome.Succeeded<String, Integer>(var value) -> "OK:" + value;
            case Outcome.CleanFailure<String, Integer>(var err, var detail) -> "CLEAN:" + err + ":" + detail;
            case Outcome.AmbiguousTimeout<String, Integer>(var detail) -> "AMBIGUOUS:" + detail;
            case Outcome.TransientFailure<String, Integer>(var detail, var cause) ->
                    "TRANSIENT:" + detail + ":" + (cause == null ? "none" : cause.getMessage());
        };
    }

    @Test
    void reqB101_ambiguousTimeoutIsSingleComponentOracleFreeRecord() {
        Outcome<String, Integer> nonNull = new Outcome.AmbiguousTimeout<>("rpc-deadline-exceeded");
        Outcome<String, Integer> nullDetail = new Outcome.AmbiguousTimeout<>(null);

        assertThat(matchOutcomeExhaustively(new Outcome.Succeeded<>("ok"))).isEqualTo("OK:ok");
        assertThat(matchOutcomeExhaustively(new Outcome.CleanFailure<>(409, "conflict")))
                .isEqualTo("CLEAN:409:conflict");
        assertThat(matchOutcomeExhaustively(nonNull)).isEqualTo("AMBIGUOUS:rpc-deadline-exceeded");
        assertThat(matchOutcomeExhaustively(nullDetail)).isEqualTo("AMBIGUOUS:null");
        assertThat(matchOutcomeExhaustively(new Outcome.TransientFailure<>("503", null)))
                .isEqualTo("TRANSIENT:503:none");

        assertThat(((Outcome.AmbiguousTimeout<String, Integer>) nullDetail).detail()).isNull();
        assertThat(new Outcome.AmbiguousTimeout<String, Integer>("x"))
                .isEqualTo(new Outcome.AmbiguousTimeout<String, Integer>("x"));

        // Reflection contract: exact 1 record component `detail` and NO appliedAuditHint / 2-arg ctor
        Class<?> cls = Outcome.AmbiguousTimeout.class;
        assertThat(cls.isRecord()).isTrue();
        RecordComponent[] components = cls.getRecordComponents();
        assertThat(components).hasSize(1);
        assertThat(components[0].getName()).isEqualTo("detail");
        assertThat(components[0].getType()).isEqualTo(String.class);

        assertThat(Arrays.stream(cls.getDeclaredMethods()).map(Method::getName))
                .as("AmbiguousTimeout must not expose appliedAuditHint")
                .doesNotContain("appliedAuditHint");

        Constructor<?>[] ctors = cls.getDeclaredConstructors();
        assertThat(ctors).hasSize(1);
        assertThat(ctors[0].getParameterTypes()).containsExactly(String.class);

        assertThatThrownBy(() -> cls.getDeclaredConstructor(String.class, boolean.class))
                .isInstanceOf(NoSuchMethodException.class);
    }

    // =========================================================================
    // REQ-B1-02: Effect-Aware Behavioral StateGraph.fingerprint()
    // =========================================================================

    sealed interface FpEffect extends Effect
            permits FpEffect.Alpha, FpEffect.Beta, FpEffect.WithTags {
        record Alpha(String label, int version) implements FpEffect {}

        record Beta(String label, int version) implements FpEffect {}

        record WithTags(Set<String> tags) implements FpEffect {}
    }

    record FpState(int step) {}

    @VerifiedWorkflow
    static class FpNoEffectSpec {
        @InitialState
        public FpState initial() {
            return new FpState(0);
        }

        @Action(name = "go")
        public StepResult<FpState, FpEffect> go(FpState s) {
            return s.step() == 0 ? StepResult.of(new FpState(1), "note-a") : StepResult.disabled();
        }
    }

    @VerifiedWorkflow
    static class FpNullEffectsSpec {
        @InitialState
        public FpState initial() {
            return new FpState(0);
        }

        @Action(name = "go")
        public StepResult<FpState, FpEffect> go(FpState s) {
            return s.step() == 0
                    ? new StepResult<>(new FpState(1), null, "note-null", false)
                    : StepResult.disabled();
        }
    }

    @VerifiedWorkflow
    static class FpEmptyEffectsSpec {
        @InitialState
        public FpState initial() {
            return new FpState(0);
        }

        @Action(name = "go")
        public StepResult<FpState, FpEffect> go(FpState s) {
            return s.step() == 0
                    ? new StepResult<>(new FpState(1), List.of(), "note-empty", false)
                    : StepResult.disabled();
        }
    }

    @VerifiedWorkflow
    static class FpAlphaV1Spec {
        @InitialState
        public FpState initial() {
            return new FpState(0);
        }

        @Action(name = "go")
        public StepResult<FpState, FpEffect> go(FpState s) {
            return s.step() == 0
                    ? StepResult.of(new FpState(1), new FpEffect.Alpha("cmd", 1), "note-1")
                    : StepResult.disabled();
        }
    }

    @VerifiedWorkflow
    static class FpAlphaV1DifferentNoteSpec {
        @InitialState
        public FpState initial() {
            return new FpState(0);
        }

        @Action(name = "go")
        public StepResult<FpState, FpEffect> go(FpState s) {
            return s.step() == 0
                    ? StepResult.of(
                            new FpState(1),
                            new FpEffect.Alpha("cmd", 1),
                            "completely-different-diagnostic-note")
                    : StepResult.disabled();
        }
    }

    @VerifiedWorkflow
    static class FpBetaV1Spec {
        @InitialState
        public FpState initial() {
            return new FpState(0);
        }

        @Action(name = "go")
        public StepResult<FpState, FpEffect> go(FpState s) {
            return s.step() == 0
                    ? StepResult.of(new FpState(1), new FpEffect.Beta("cmd", 1), "note-1")
                    : StepResult.disabled();
        }
    }

    @VerifiedWorkflow
    static class FpAlphaV2Spec {
        @InitialState
        public FpState initial() {
            return new FpState(0);
        }

        @Action(name = "go")
        public StepResult<FpState, FpEffect> go(FpState s) {
            return s.step() == 0
                    ? StepResult.of(new FpState(1), new FpEffect.Alpha("cmd", 2), "note-1")
                    : StepResult.disabled();
        }
    }

    @VerifiedWorkflow
    static class FpAlphaThenBetaSpec {
        @InitialState
        public FpState initial() {
            return new FpState(0);
        }

        @Action(name = "go")
        public StepResult<FpState, FpEffect> go(FpState s) {
            return s.step() == 0
                    ? StepResult.of(
                            new FpState(1),
                            List.of(new FpEffect.Alpha("cmd", 1), new FpEffect.Beta("cmd", 2)),
                            "multi")
                    : StepResult.disabled();
        }
    }

    @VerifiedWorkflow
    static class FpBetaThenAlphaSpec {
        @InitialState
        public FpState initial() {
            return new FpState(0);
        }

        @Action(name = "go")
        public StepResult<FpState, FpEffect> go(FpState s) {
            return s.step() == 0
                    ? StepResult.of(
                            new FpState(1),
                            List.of(new FpEffect.Beta("cmd", 2), new FpEffect.Alpha("cmd", 1)),
                            "multi")
                    : StepResult.disabled();
        }
    }

    @VerifiedWorkflow
    static class FpSetOrderASpec {
        @InitialState
        public FpState initial() {
            return new FpState(0);
        }

        @Action(name = "branch")
        public StepResult<FpState, FpEffect> branch(FpState s, @Range(min = 1, max = 4) int target) {
            if (s.step() >= 2) {
                return StepResult.disabled();
            }
            Set<String> orderedA = Collections.unmodifiableSet(
                    new LinkedHashSet<>(List.of("zeta", "alpha", "mid-" + target)));
            return StepResult.of(
                    new FpState(s.step() + 1),
                    new FpEffect.WithTags(orderedA),
                    "order-a");
        }
    }

    @VerifiedWorkflow
    static class FpSetOrderBSpec {
        @InitialState
        public FpState initial() {
            return new FpState(0);
        }

        @Action(name = "branch")
        public StepResult<FpState, FpEffect> branch(FpState s, @Range(min = 1, max = 4) int target) {
            if (s.step() >= 2) {
                return StepResult.disabled();
            }
            Set<String> orderedB = Collections.unmodifiableSet(
                    new LinkedHashSet<>(List.of("mid-" + target, "zeta", "alpha")));
            return StepResult.of(
                    new FpState(s.step() + 1),
                    new FpEffect.WithTags(orderedB),
                    "order-b");
        }
    }

    @VerifiedWorkflow
    static class FpSetDifferentContentSpec {
        @InitialState
        public FpState initial() {
            return new FpState(0);
        }

        @Action(name = "branch")
        public StepResult<FpState, FpEffect> branch(FpState s, @Range(min = 1, max = 4) int target) {
            if (s.step() >= 2) {
                return StepResult.disabled();
            }
            Set<String> different = Collections.unmodifiableSet(
                    new LinkedHashSet<>(List.of("omega", "alpha", "mid-" + target)));
            return StepResult.of(
                    new FpState(s.step() + 1),
                    new FpEffect.WithTags(different),
                    "diff");
        }
    }

    @Test
    void reqB102_stateGraphFingerprintIsEffectAwareAndOrderSensitive() {
        VerificationOptions noDeadEffects = VerificationOptions.defaults().withCheckDeadEffects(false);

        String fpNoEffect = JavaModelChecker.verify(new FpNoEffectSpec(), noDeadEffects).graph().fingerprint();
        String fpNullEffects = JavaModelChecker.verify(new FpNullEffectsSpec(), noDeadEffects).graph().fingerprint();
        String fpEmptyEffects = JavaModelChecker.verify(new FpEmptyEffectsSpec(), noDeadEffects).graph().fingerprint();
        String fpAlphaV1 = JavaModelChecker.verify(new FpAlphaV1Spec(), noDeadEffects).graph().fingerprint();
        String fpAlphaV1DiffNote =
                JavaModelChecker.verify(new FpAlphaV1DifferentNoteSpec(), noDeadEffects).graph().fingerprint();
        String fpBetaV1 = JavaModelChecker.verify(new FpBetaV1Spec(), noDeadEffects).graph().fingerprint();
        String fpAlphaV2 = JavaModelChecker.verify(new FpAlphaV2Spec(), noDeadEffects).graph().fingerprint();
        String fpAlphaThenBeta =
                JavaModelChecker.verify(new FpAlphaThenBetaSpec(), noDeadEffects).graph().fingerprint();
        String fpBetaThenAlpha =
                JavaModelChecker.verify(new FpBetaThenAlphaSpec(), noDeadEffects).graph().fingerprint();

        for (String fp : List.of(
                fpNoEffect,
                fpNullEffects,
                fpEmptyEffects,
                fpAlphaV1,
                fpAlphaV1DiffNote,
                fpBetaV1,
                fpAlphaV2,
                fpAlphaThenBeta,
                fpBetaThenAlpha)) {
            assertThat(fp).matches(SHA256_HEX);
        }

        // (a) Effect vs no effect changes fingerprint
        assertThat(fpAlphaV1)
                .as("Emitting an effect must change StateGraph.fingerprint() compared to no effect")
                .isNotEqualTo(fpNoEffect);

        // (b) Different effect subtype with identical payload changes fingerprint
        assertThat(fpAlphaV1)
                .as("Different effect subtypes with identical payload must produce distinct fingerprints")
                .isNotEqualTo(fpBetaV1);

        // (c) Different effect record payload changes fingerprint
        assertThat(fpAlphaV1)
                .as("Different effect payload must produce distinct fingerprints")
                .isNotEqualTo(fpAlphaV2);

        // (d) Swapped multi-effect order changes fingerprint
        assertThat(fpAlphaThenBeta)
                .as("Swapping multi-effect list order [A, B] vs [B, A] must change fingerprint")
                .isNotEqualTo(fpBetaThenAlpha);

        // Unchanged on note() delta
        assertThat(fpAlphaV1)
                .as("Changing non-behavioral edge.note() must NOT change fingerprint")
                .isEqualTo(fpAlphaV1DiffNote);

        // Unchanged on null vs List.of() effects
        assertThat(fpNullEffects)
                .as("null effects list must hash identically to List.of()")
                .isEqualTo(fpEmptyEffects)
                .isEqualTo(fpNoEffect);
    }

    @Test
    void reqB102_stateGraphFingerprintMatchesAcrossWorkersAndCanonicalSetOrderInEffects() {
        VerificationOptions serialOpts = VerificationOptions.defaults()
                .withWorkers(1)
                .withCheckDeadEffects(false);
        VerificationOptions parallelOpts = VerificationOptions.defaults()
                .withWorkers(4)
                .withCheckDeadEffects(false);

        VerificationReport<FpState> r1A = JavaModelChecker.verify(new FpSetOrderASpec(), serialOpts);
        VerificationReport<FpState> r4A = JavaModelChecker.verify(new FpSetOrderASpec(), parallelOpts);
        VerificationReport<FpState> r1B = JavaModelChecker.verify(new FpSetOrderBSpec(), serialOpts);
        VerificationReport<FpState> r4B = JavaModelChecker.verify(new FpSetOrderBSpec(), parallelOpts);
        VerificationReport<FpState> r1Diff = JavaModelChecker.verify(new FpSetDifferentContentSpec(), serialOpts);

        assertThat(r1A.graphFingerprint()).matches(SHA256_HEX);
        assertThat(r1A.graphFingerprint()).isEqualTo(r1A.graph().fingerprint());
        assertThat(r4A.graphFingerprint()).isEqualTo(r1A.graphFingerprint());
        assertThat(r1B.graphFingerprint())
                .as("Canonical Set serialization inside effects must be iteration-order independent")
                .isEqualTo(r1A.graphFingerprint());
        assertThat(r4B.graphFingerprint()).isEqualTo(r1A.graphFingerprint());
        assertThat(r1Diff.graphFingerprint())
                .as("Anti-vacuous control: changing Set content inside effect must change fingerprint")
                .isNotEqualTo(r1A.graphFingerprint());
    }

    // =========================================================================
    // REQ-B1-03: Post-Initial (step > 0) State Immutability Enforcement
    // =========================================================================

    enum Tag {
        A,
        B
    }

    enum SymActor {
        @Symmetric(group = "actors")
        A1,
        @Symmetric(group = "actors")
        A2
    }

    record SetState(int step, Set<String> items) {}

    record ListState(int step, List<String> items) {}

    record MapState(int step, Map<String, Integer> entries) {}

    record EnumSetState(int step, Set<Tag> tags) {}

    record StringArrayState(int step, String[] tags) {}

    record IntArrayState(int step, int[] counts) {}

    record OptionalNestedState(int step, Optional<List<String>> maybeItems) {}

    record InnerMapBox(Map<String, Integer> inner) {}

    record NestedRecordState(int step, InnerMapBox box) {}

    record SymSetState(int step, Set<SymActor> actors) {}

    @VerifiedWorkflow
    static class Step1HashSetSpec {
        @InitialState
        public SetState initial() {
            return new SetState(0, Set.of("init"));
        }

        @Action
        public StepResult<SetState, Effect> mutate(SetState s) {
            return s.step() == 0
                    ? StepResult.of(new SetState(1, new HashSet<>(Set.of("init", "bad"))), "mutable-set")
                    : StepResult.disabled();
        }
    }

    @VerifiedWorkflow
    static class Step1ArrayListSpec {
        @InitialState
        public ListState initial() {
            return new ListState(0, List.of("init"));
        }

        @Action
        public StepResult<ListState, Effect> mutate(ListState s) {
            return s.step() == 0
                    ? StepResult.of(new ListState(1, new ArrayList<>(List.of("init", "bad"))), "mutable-list")
                    : StepResult.disabled();
        }
    }

    @VerifiedWorkflow
    static class Step1HashMapSpec {
        @InitialState
        public MapState initial() {
            return new MapState(0, Map.of("k", 1));
        }

        @Action
        public StepResult<MapState, Effect> mutate(MapState s) {
            if (s.step() != 0) {
                return StepResult.disabled();
            }
            Map<String, Integer> m = new HashMap<>();
            m.put("k", 2);
            return StepResult.of(new MapState(1, m), "mutable-map");
        }
    }

    @VerifiedWorkflow
    static class Step1EnumSetSpec {
        @InitialState
        public EnumSetState initial() {
            return new EnumSetState(0, Set.of());
        }

        @Action
        public StepResult<EnumSetState, Effect> mutate(EnumSetState s) {
            return s.step() == 0
                    ? StepResult.of(new EnumSetState(1, EnumSet.of(Tag.A)), "enum-set")
                    : StepResult.disabled();
        }
    }

    @VerifiedWorkflow
    static class InitialArraysAsListSpec {
        @InitialState
        public ListState initial() {
            return new ListState(0, Arrays.asList("a", "b"));
        }
    }

    @VerifiedWorkflow
    static class Step1ArraysAsListSpec {
        @InitialState
        public ListState initial() {
            return new ListState(0, List.of("a"));
        }

        @Action
        public StepResult<ListState, Effect> mutate(ListState s) {
            return s.step() == 0
                    ? StepResult.of(new ListState(1, Arrays.asList("a", "b")), "arrays-as-list")
                    : StepResult.disabled();
        }
    }

    @VerifiedWorkflow
    static class Step1StringArraySpec {
        @InitialState
        public StringArrayState initial() {
            return new StringArrayState(0, null);
        }

        @Action
        public StepResult<StringArrayState, Effect> mutate(StringArrayState s) {
            return s.step() == 0
                    ? StepResult.of(new StringArrayState(1, new String[] {"bad"}), "string-array")
                    : StepResult.disabled();
        }
    }

    @VerifiedWorkflow
    static class Step1IntArraySpec {
        @InitialState
        public IntArrayState initial() {
            return new IntArrayState(0, null);
        }

        @Action
        public StepResult<IntArrayState, Effect> mutate(IntArrayState s) {
            return s.step() == 0
                    ? StepResult.of(new IntArrayState(1, new int[] {1, 2}), "int-array")
                    : StepResult.disabled();
        }
    }

    @VerifiedWorkflow
    static class Step1OptionalNestedSpec {
        @InitialState
        public OptionalNestedState initial() {
            return new OptionalNestedState(0, Optional.empty());
        }

        @Action
        public StepResult<OptionalNestedState, Effect> mutate(OptionalNestedState s) {
            return s.step() == 0
                    ? StepResult.of(
                            new OptionalNestedState(1, Optional.of(new ArrayList<>(List.of("sneaky")))),
                            "optional-nested")
                    : StepResult.disabled();
        }
    }

    @VerifiedWorkflow
    static class Step1NestedRecordSpec {
        @InitialState
        public NestedRecordState initial() {
            return new NestedRecordState(0, new InnerMapBox(Map.of("ok", 1)));
        }

        @Action
        public StepResult<NestedRecordState, Effect> mutate(NestedRecordState s) {
            return s.step() == 0
                    ? StepResult.of(
                            new NestedRecordState(1, new InnerMapBox(new HashMap<>(Map.of("bad", 2)))),
                            "record-nested")
                    : StepResult.disabled();
        }
    }

    @VerifiedWorkflow
    static class Step1SymmetryMaskedHashSetSpec {
        @InitialState
        public SymSetState initial() {
            return new SymSetState(0, Set.of());
        }

        @Action
        public StepResult<SymSetState, Effect> assign(SymSetState s, SymActor actor) {
            if (s.step() != 0) {
                return StepResult.disabled();
            }
            Set<SymActor> mutable = new HashSet<>();
            mutable.add(actor);
            return StepResult.of(new SymSetState(1, mutable), "assign-" + actor);
        }
    }

    @VerifiedWorkflow
    static class StutteringEqualsMutableWrapperSpec {
        @InitialState
        public ListState initial() {
            return new ListState(0, List.of("a", "b"));
        }

        @Action
        public StepResult<ListState, Effect> stutterWithMutableWrapper(ListState s) {
            // equals(s) == true, but wraps s.items() in a mutable ArrayList!
            return StepResult.of(new ListState(s.step(), new ArrayList<>(s.items())), "stutter-mutable");
        }
    }

    @VerifiedWorkflow
    static class IdempotenceSecondCallMutableSpec {
        @InitialState
        public ListState initial() {
            return new ListState(0, List.of("init"));
        }

        @Action(name = "applyOnce", idempotent = true)
        public StepResult<ListState, Effect> applyOnce(ListState s) {
            if (s.step() == 0) {
                // First call returns immutable state
                return StepResult.of(new ListState(1, List.of("applied")), "first-call");
            }
            // Second call (during idempotence check) returns equals-identical mutable ArrayList!
            return StepResult.of(new ListState(1, new ArrayList<>(List.of("applied"))), "second-call-mutable");
        }
    }

    @VerifiedWorkflow
    static class ReplayTokenProducerSpec {
        @InitialState
        public ListState initial() {
            return new ListState(0, List.of("init"));
        }

        @Action(name = "step")
        public StepResult<ListState, Effect> step(ListState s) {
            return s.step() == 0
                    ? StepResult.of(new ListState(1, List.of("fail-here")), "step")
                    : StepResult.disabled();
        }

        @Invariant("mustStayZero")
        public boolean mustStayZero(ListState s) {
            return s.step() == 0;
        }
    }

    @VerifiedWorkflow
    static class ReplayMutableTargetSpec {
        @InitialState
        public ListState initial() {
            return new ListState(0, List.of("init"));
        }

        @Action(name = "step")
        public StepResult<ListState, Effect> step(ListState s) {
            return s.step() == 0
                    ? StepResult.of(new ListState(1, new ArrayList<>(List.of("mutable-on-replay"))), "step")
                    : StepResult.disabled();
        }

        @Invariant("mustStayZero")
        public boolean mustStayZero(ListState s) {
            return s.step() == 0;
        }
    }

    record CleanPositiveState(
            int step,
            Set<SymActor> actors,
            List<String> items,
            Map<String, Integer> counts,
            Optional<List<String>> maybeExtra,
            InnerMapBox box) {}

    @VerifiedWorkflow(name = "PositiveImmutableControl")
    static class PositiveImmutableControlSpec {
        @InitialState
        public CleanPositiveState initial() {
            return new CleanPositiveState(
                    0,
                    Set.of(),
                    List.of("init"),
                    Map.of("k", 0),
                    Optional.of(List.of("opt")),
                    new InnerMapBox(Map.of("in", 0)));
        }

        @Action(name = "alwaysDisabled")
        public StepResult<CleanPositiveState, Effect> alwaysDisabled(CleanPositiveState s) {
            return StepResult.disabled();
        }

        @Action(name = "noopSelf")
        public StepResult<CleanPositiveState, Effect> noopSelf(CleanPositiveState s) {
            return StepResult.noOp(s, "identity-noop");
        }

        @Action(name = "advance", idempotent = true)
        public StepResult<CleanPositiveState, Effect> advance(CleanPositiveState s, SymActor actor) {
            if (s.step() >= 1) {
                return StepResult.noOp(s, "already-advanced");
            }
            return StepResult.of(
                    new CleanPositiveState(
                            1,
                            Set.of(actor),
                            List.of("init", actor.name()),
                            Map.of("k", 1),
                            Optional.of(List.of("opt", actor.name())),
                            new InnerMapBox(Map.of("in", 1))),
                    "advanced");
        }
    }

    private void assertRejectedEverywhere(String label, Object spec) {
        PropertyOptions propOpts = new PropertyOptions(20, 5, 42L, false, 0);

        assertThatThrownBy(() -> JavaModelChecker.verify(spec, VerificationOptions.defaults().withWorkers(1)))
                .as("[%s] serial JavaModelChecker must throw unwrapped IllegalStateException", label)
                .isInstanceOf(IllegalStateException.class);

        assertThatThrownBy(() -> JavaModelChecker.verify(spec, VerificationOptions.defaults().withWorkers(4)))
                .as("[%s] parallel JavaModelChecker (workers=4) must throw unwrapped IllegalStateException", label)
                .isInstanceOf(IllegalStateException.class);

        assertThatThrownBy(() -> PropertyExplorer.explore(spec, propOpts))
                .as("[%s] PropertyExplorer.explore must throw unwrapped IllegalStateException", label)
                .isInstanceOf(IllegalStateException.class);
    }

    @Test
    void reqB103_rejectsPostInitialMutableCollectionsArraysAndNestedContainers() {
        assertRejectedEverywhere("Step1HashSet", new Step1HashSetSpec());
        assertRejectedEverywhere("Step1ArrayList", new Step1ArrayListSpec());
        assertRejectedEverywhere("Step1HashMap", new Step1HashMapSpec());
        assertRejectedEverywhere("Step1EnumSet", new Step1EnumSetSpec());
        assertRejectedEverywhere("InitialArraysAsList", new InitialArraysAsListSpec());
        assertRejectedEverywhere("Step1ArraysAsList", new Step1ArraysAsListSpec());
        assertRejectedEverywhere("Step1StringArray", new Step1StringArraySpec());
        assertRejectedEverywhere("Step1IntArray", new Step1IntArraySpec());
        assertRejectedEverywhere("Step1OptionalNested", new Step1OptionalNestedSpec());
        assertRejectedEverywhere("Step1NestedRecord", new Step1NestedRecordSpec());
        assertRejectedEverywhere("StutteringEqualsMutableWrapper", new StutteringEqualsMutableWrapperSpec());
    }

    @Test
    void reqB103_rejectsMutableStateBeforeSymmetryCanonicalization() {
        VerificationOptions symSerial = VerificationOptions.defaults()
                .withWorkers(1)
                .withSymmetryReduction(true);
        VerificationOptions symParallel = VerificationOptions.defaults()
                .withWorkers(4)
                .withSymmetryReduction(true);

        assertThatThrownBy(() -> JavaModelChecker.verify(new Step1SymmetryMaskedHashSetSpec(), symSerial))
                .as("Symmetry canonicalization must NOT mask post-initial HashSet (serial)")
                .isInstanceOf(IllegalStateException.class);

        assertThatThrownBy(() -> JavaModelChecker.verify(new Step1SymmetryMaskedHashSetSpec(), symParallel))
                .as("Symmetry canonicalization must NOT mask post-initial HashSet (workers=4)")
                .isInstanceOf(IllegalStateException.class);
    }

    @Test
    void reqB103_rejectsIdempotenceSecondCallMutableReturn() {
        VerificationOptions idempSerial = VerificationOptions.defaults()
                .withWorkers(1)
                .withCheckIdempotence(true);
        VerificationOptions idempParallel = VerificationOptions.defaults()
                .withWorkers(4)
                .withCheckIdempotence(true);
        PropertyOptions propOpts = new PropertyOptions(20, 5, 42L, false, 0);

        assertThatThrownBy(() -> JavaModelChecker.verify(new IdempotenceSecondCallMutableSpec(), idempSerial))
                .as("Idempotence 2nd-call mutable return must throw IllegalStateException (serial)")
                .isInstanceOf(IllegalStateException.class);

        assertThatThrownBy(() -> JavaModelChecker.verify(new IdempotenceSecondCallMutableSpec(), idempParallel))
                .as("Idempotence 2nd-call mutable return must throw IllegalStateException (workers=4)")
                .isInstanceOf(IllegalStateException.class);

        assertThatThrownBy(() -> PropertyExplorer.explore(new IdempotenceSecondCallMutableSpec(), propOpts))
                .as("Idempotence 2nd-call mutable return must throw IllegalStateException in PropertyExplorer")
                .isInstanceOf(IllegalStateException.class);
    }

    @Test
    void reqB103_propertyExplorerReplayRejectsPostInitialMutableState() {
        PropertyReport<ListState> producer = PropertyExplorer.explore(
                new ReplayTokenProducerSpec(),
                new PropertyOptions(10, 5, 7L, false, 0));
        assertThat(producer.passed()).isFalse();
        assertThat(producer.replayToken()).isNotNull().startsWith("v4j1_");

        assertThatThrownBy(() -> PropertyExplorer.replay(new ReplayMutableTargetSpec(), producer.replayToken()))
                .as("PropertyExplorer.replay must throw unwrapped IllegalStateException on mutable nextState")
                .isInstanceOf(IllegalStateException.class);
    }

    @Test
    void reqB103_positiveControlDisabledNoOpAndImmutableCollectionsPass() {
        VerificationReport<CleanPositiveState> r1 = JavaModelChecker.verify(
                new PositiveImmutableControlSpec(),
                VerificationOptions.defaults().withWorkers(1).withSymmetryReduction(true).withCheckIdempotence(true));
        assertThat(r1.passed()).isTrue();

        VerificationReport<CleanPositiveState> r4 = JavaModelChecker.verify(
                new PositiveImmutableControlSpec(),
                VerificationOptions.defaults().withWorkers(4).withSymmetryReduction(true).withCheckIdempotence(true));
        assertThat(r4.passed()).isTrue();

        PropertyReport<CleanPositiveState> pr = PropertyExplorer.explore(
                new PositiveImmutableControlSpec(),
                new PropertyOptions(20, 10, 99L, true, 50));
        assertThat(pr.passed()).isTrue();
    }

    // =========================================================================
    // REQ-B1-04 (Core Part): Mutable Final Fields & Impure JDK APIs
    // =========================================================================

    @Test
    void reqB104_purityRulesRejectsMutableFinalFieldsAndImpureJdkApis() {
        List<String> impureCases = List.of(
                // Mutable final fields
                "b1_impure_final_atomic_int",
                "b1_impure_final_atomic_ref",
                "b1_impure_final_list_interface",
                "b1_impure_final_map_interface",
                "b1_impure_final_concurrent_map",
                "b1_impure_final_hashmap",
                "b1_impure_static_final_hashset",
                "b1_impure_final_int_array",
                "b1_impure_final_string_builder",
                "b1_impure_static_final_list_clinit",
                // Impure JDK APIs
                "b1_impure_process_builder",
                "b1_impure_runtime",
                "b1_impure_thread_local_direct",
                "b1_impure_thread_local_subclass",
                "b1_impure_long_adder",
                "b1_impure_atomic_boolean");

        for (String fixtureCase : impureCases) {
            String pkg = FIXTURES_ROOT + fixtureCase;
            assertThatThrownBy(() -> PurityRules.assertVerifiedWorkflowPurity(pkg))
                    .as("Expected PurityRules AssertionError for fixture package: %s", pkg)
                    .isInstanceOf(AssertionError.class);
        }
    }

    @Test
    void reqB104_purityRulesAcceptsStaticImmutableConstantsLocalBuildersAndStatelessDelegate() {
        assertThatCode(() -> PurityRules.assertVerifiedWorkflowPurity(
                FIXTURES_ROOT + "b1_clean_static_immutable_and_local_builder"))
                .as("Static final Set.of/List.of/Map.of and local new HashSet<>(...) in @Action must pass")
                .doesNotThrowAnyException();

        assertThatCode(() -> PurityRules.assertVerifiedWorkflowPurity(
                FIXTURES_ROOT + "b1_clean_stateless_delegate"))
                .as("Stateless delegate field (private final CleanHelper delegate = new CleanHelper()) must pass")
                .doesNotThrowAnyException();
    }

    // =========================================================================
    // REQ-B1-05: Remove Dead EffectHandler<E>
    // =========================================================================

    @Test
    void reqB105_deadEffectHandlerClassIsRemoved() {
        assertThatThrownBy(() -> Class.forName("io.verity4j.core.effect.EffectHandler"))
                .as("Dead EffectHandler interface must be deleted from verity4j-core")
                .isInstanceOf(ClassNotFoundException.class);
    }
}
