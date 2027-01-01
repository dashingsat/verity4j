package io.verity4j.api;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.verity4j.core.effect.Effect;
import io.verity4j.core.effect.ObservedStep;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * Contract tests for {@link ObservedStep} covering REQ-P2-001:
 * equality/hashCode with effects (including ordering sensitivity),
 * defensive copying of mutable input lists, immutability of returned collections,
 * null-element rejection, and factory equivalence across 2/3/4/5-arg {@code of(...)} overloads.
 */
class ObservedStepContractTest {

    sealed interface SampleEffect extends Effect permits SampleEffect.Emit, SampleEffect.Notify {
        record Emit(String payload) implements SampleEffect {}

        record Notify(int recipientId) implements SampleEffect {}
    }

    @Test
    void equalityAndHashCodeRespectEmittedEffectsAndOrder() {
        SampleEffect e1 = new SampleEffect.Emit("alpha");
        SampleEffect e2 = new SampleEffect.Notify(7);

        ObservedStep<String> stepA =
                ObservedStep.of("approve", List.of("alice", 1), "EXECUTING", List.of(e1, e2), "ok");
        ObservedStep<String> stepB =
                new ObservedStep<>("approve", List.of("alice", 1), "EXECUTING", List.of(e1, e2), "ok");
        ObservedStep<String> swappedEffects =
                ObservedStep.of("approve", List.of("alice", 1), "EXECUTING", List.of(e2, e1), "ok");
        ObservedStep<String> missingEffect =
                ObservedStep.of("approve", List.of("alice", 1), "EXECUTING", List.of(e1), "ok");
        ObservedStep<String> extraEffect =
                ObservedStep.of("approve", List.of("alice", 1), "EXECUTING", List.of(e1, e2, e1), "ok");
        ObservedStep<String> differentPayload =
                ObservedStep.of(
                        "approve",
                        List.of("alice", 1),
                        "EXECUTING",
                        List.of(new SampleEffect.Emit("beta"), e2),
                        "ok");
        ObservedStep<String> noEffects =
                ObservedStep.of("approve", List.of("alice", 1), "EXECUTING", List.of(), "ok");

        assertThat(stepA).isEqualTo(stepB);
        assertThat(stepA.hashCode()).isEqualTo(stepB.hashCode());

        assertThat(stepA).isNotEqualTo(swappedEffects);
        assertThat(stepA).isNotEqualTo(missingEffect);
        assertThat(stepA).isNotEqualTo(extraEffect);
        assertThat(stepA).isNotEqualTo(differentPayload);
        assertThat(stepA).isNotEqualTo(noEffects);
    }

    @Test
    void nullNormalizationPreservesEqualityAndHashCode() {
        ObservedStep<String> fromNulls = new ObservedStep<>("noop", null, "IDLE", null, null);
        ObservedStep<String> fromEmpties =
                new ObservedStep<>("noop", List.of(), "IDLE", List.of(), "");

        assertThat(fromNulls).isEqualTo(fromEmpties);
        assertThat(fromNulls.hashCode()).isEqualTo(fromEmpties.hashCode());
        assertThat(fromNulls.args()).isEmpty();
        assertThat(fromNulls.emittedEffects()).isEmpty();
        assertThat(fromNulls.note()).isEmpty();
    }

    @Test
    void defensivelyCopiesMutableInputListsAcrossConstructorAndFactories() {
        List<Object> mutableArgs = new ArrayList<>(List.of("arg1", 42));
        SampleEffect e1 = new SampleEffect.Emit("first");
        SampleEffect e2 = new SampleEffect.Notify(2);
        List<SampleEffect> mutableEffects = new ArrayList<>(List.of(e1));

        ObservedStep<String> viaCtor =
                new ObservedStep<>("act", mutableArgs, "S1", new ArrayList<>(mutableEffects), "n");
        ObservedStep<String> via3Arg = ObservedStep.of("act", "S1", mutableEffects);
        ObservedStep<String> via4Arg = ObservedStep.of("act", mutableArgs, "S1", "n");
        ObservedStep<String> via5Arg = ObservedStep.of("act", mutableArgs, "S1", mutableEffects, "n");

        // Mutate caller-owned lists after construction
        mutableArgs.set(0, "mutated");
        mutableArgs.add("extra");
        mutableEffects.set(0, e2);
        mutableEffects.add(e1);

        assertThat(viaCtor.args()).containsExactly("arg1", 42);
        assertThat(viaCtor.emittedEffects()).containsExactly(e1);

        assertThat(via3Arg.emittedEffects()).containsExactly(e1);

        assertThat(via4Arg.args()).containsExactly("arg1", 42);
        assertThat(via4Arg.emittedEffects()).isEmpty();

        assertThat(via5Arg.args()).containsExactly("arg1", 42);
        assertThat(via5Arg.emittedEffects()).containsExactly(e1);
    }

    @Test
    void returnedArgsAndEmittedEffectsAreStrictlyImmutable() {
        SampleEffect e1 = new SampleEffect.Emit("one");
        ObservedStep<String> step =
                ObservedStep.of("dispatch", List.of("x", 1), "RUNNING", List.of(e1), "note");

        assertThatThrownBy(() -> step.args().add("y"))
                .isInstanceOf(UnsupportedOperationException.class);
        assertThatThrownBy(() -> step.args().remove(0))
                .isInstanceOf(UnsupportedOperationException.class);
        assertThatThrownBy(() -> step.args().set(0, "z"))
                .isInstanceOf(UnsupportedOperationException.class);
        assertThatThrownBy(() -> step.args().clear())
                .isInstanceOf(UnsupportedOperationException.class);

        assertThatThrownBy(() -> step.emittedEffects().add(new SampleEffect.Notify(9)))
                .isInstanceOf(UnsupportedOperationException.class);
        assertThatThrownBy(() -> step.emittedEffects().remove(0))
                .isInstanceOf(UnsupportedOperationException.class);
        assertThatThrownBy(() -> step.emittedEffects().set(0, new SampleEffect.Notify(9)))
                .isInstanceOf(UnsupportedOperationException.class);
        assertThatThrownBy(() -> step.emittedEffects().clear())
                .isInstanceOf(UnsupportedOperationException.class);
    }

    @Test
    void rejectsNullElementsInArgsAndEmittedEffects() {
        List<Object> argsWithNull = new ArrayList<>();
        argsWithNull.add("valid");
        argsWithNull.add(null);

        List<SampleEffect> effectsWithNull = new ArrayList<>();
        effectsWithNull.add(new SampleEffect.Emit("ok"));
        effectsWithNull.add(null);

        assertThatThrownBy(() -> new ObservedStep<>("a", argsWithNull, "S", List.of(), "n"))
                .isInstanceOf(NullPointerException.class);
        assertThatThrownBy(() -> ObservedStep.of("a", argsWithNull, "S", "n"))
                .isInstanceOf(NullPointerException.class);
        assertThatThrownBy(() -> ObservedStep.of("a", argsWithNull, "S", List.of(), "n"))
                .isInstanceOf(NullPointerException.class);

        assertThatThrownBy(() -> new ObservedStep<>("a", List.of(), "S", new ArrayList<>(effectsWithNull), "n"))
                .isInstanceOf(NullPointerException.class);
        assertThatThrownBy(() -> ObservedStep.of("a", "S", effectsWithNull))
                .isInstanceOf(NullPointerException.class);
        assertThatThrownBy(() -> ObservedStep.of("a", List.of(), "S", effectsWithNull, "n"))
                .isInstanceOf(NullPointerException.class);
    }

    @Test
    void factoryOverloadsAreMutuallyEquivalent() {
        SampleEffect e1 = new SampleEffect.Emit("payload");
        List<SampleEffect> subtypeList = List.of(e1);

        // 2-arg equivalence
        ObservedStep<String> twoArg = ObservedStep.of("start", "OPEN");
        assertThat(twoArg)
                .isEqualTo(ObservedStep.of("start", "OPEN", List.of()))
                .isEqualTo(ObservedStep.of("start", "OPEN", null))
                .isEqualTo(ObservedStep.of("start", List.of(), "OPEN", ""))
                .isEqualTo(ObservedStep.of("start", null, "OPEN", null))
                .isEqualTo(ObservedStep.of("start", List.of(), "OPEN", List.of(), ""))
                .isEqualTo(ObservedStep.of("start", null, "OPEN", null, null))
                .isEqualTo(new ObservedStep<>("start", List.of(), "OPEN", List.of(), ""));

        // 3-arg equivalence (with covariant List<? extends Effect>)
        ObservedStep<String> threeArg = ObservedStep.of("send", "SENT", subtypeList);
        assertThat(threeArg)
                .isEqualTo(ObservedStep.of("send", List.of(), "SENT", subtypeList, ""))
                .isEqualTo(ObservedStep.of("send", null, "SENT", subtypeList, null))
                .isEqualTo(new ObservedStep<>("send", List.of(), "SENT", List.of(e1), ""));

        // 4-arg equivalence
        ObservedStep<String> fourArg = ObservedStep.of("retry", List.of(1, "v2"), "RETRY", "attempt");
        assertThat(fourArg)
                .isEqualTo(ObservedStep.of("retry", List.of(1, "v2"), "RETRY", List.of(), "attempt"))
                .isEqualTo(ObservedStep.of("retry", List.of(1, "v2"), "RETRY", null, "attempt"))
                .isEqualTo(new ObservedStep<>("retry", List.of(1, "v2"), "RETRY", List.of(), "attempt"));

        // 5-arg equivalence
        ObservedStep<String> fiveArg =
                ObservedStep.of("finish", List.of(99), "DONE", subtypeList, "completed");
        assertThat(fiveArg)
                .isEqualTo(new ObservedStep<>("finish", List.of(99), "DONE", List.of(e1), "completed"));
    }
}
