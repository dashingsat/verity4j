package io.verifiedworkflow.temporal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.verifiedworkflow.core.effect.Effect;
import io.verifiedworkflow.core.effect.EffectDispatcher;
import io.verifiedworkflow.core.effect.StepResult;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Deque;
import java.util.LinkedList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;

/**
 * Independent Red-Phase tests for {@link TemporalEffectRunner} covering
 * REQ-V2-BLD-006 and ADV-V2-BLD-05 Part A.
 */
class TemporalEffectRunnerTest {

    sealed interface TestEffect extends Effect permits
            TestEffect.First,
            TestEffect.Second,
            TestEffect.Third {
        record First(int id) implements TestEffect {}

        record Second(String label) implements TestEffect {}

        record Third(boolean flag) implements TestEffect {}
    }

    @Test
    void dispatchesAllStepResultEffectsInOrder() {
        List<String> dispatchLog = new ArrayList<>();
        EffectDispatcher<TestEffect, String> dispatcher = effect -> {
            String rendered = switch (effect) {
                case TestEffect.First f -> "first:" + f.id();
                case TestEffect.Second s -> "second:" + s.label();
                case TestEffect.Third t -> "third:" + t.flag();
            };
            dispatchLog.add(rendered);
            return rendered;
        };

        // 1. Multi-effect StepResult invokes dispatcher in exact FIFO order
        StepResult<String, TestEffect> multi = StepResult.of(
                "next-state",
                List.of(
                        new TestEffect.First(1),
                        new TestEffect.Second("two"),
                        new TestEffect.Third(true)),
                "emit three effects");

        List<String> multiResults = TemporalEffectRunner.dispatchAll(multi, dispatcher);
        assertThat(multiResults).containsExactly("first:1", "second:two", "third:true");
        assertThat(dispatchLog).containsExactly("first:1", "second:two", "third:true");

        // 2. Single-effect and empty-effect StepResults
        dispatchLog.clear();
        StepResult<String, TestEffect> single =
                StepResult.of("s2", new TestEffect.First(42), "single effect");
        assertThat(TemporalEffectRunner.dispatchAll(single, dispatcher))
                .containsExactly("first:42");
        assertThat(dispatchLog).containsExactly("first:42");

        dispatchLog.clear();
        StepResult<String, TestEffect> empty = StepResult.of("s3", "no effects");
        assertThat(TemporalEffectRunner.dispatchAll(empty, dispatcher)).isEmpty();
        assertThat(dispatchLog).isEmpty();

        // 3. dispatchQueue(Deque, dispatcher) drains FIFO and empties the deque
        dispatchLog.clear();
        Deque<TestEffect> pending = new ArrayDeque<>();
        pending.addLast(new TestEffect.First(10));
        pending.addLast(new TestEffect.Second("mid"));
        pending.addLast(new TestEffect.Third(false));

        List<String> queueResults = TemporalEffectRunner.dispatchQueue(pending, dispatcher);
        assertThat(queueResults).containsExactly("first:10", "second:mid", "third:false");
        assertThat(dispatchLog).containsExactly("first:10", "second:mid", "third:false");
        assertThat(pending)
                .as("dispatchQueue must completely drain pendingEffects")
                .isEmpty();

        // Empty deque dispatches 0 effects
        dispatchLog.clear();
        assertThat(TemporalEffectRunner.dispatchQueue(pending, dispatcher)).isEmpty();
        assertThat(dispatchLog).isEmpty();
    }

    @Test
    void rejectsNullDispatcherNullEffectAndPropagatesFailure() {
        AtomicInteger callCount = new AtomicInteger(0);
        EffectDispatcher<TestEffect, String> countingDispatcher = effect -> {
            callCount.incrementAndGet();
            return switch (effect) {
                case TestEffect.First f -> "first:" + f.id();
                case TestEffect.Second s -> "second:" + s.label();
                case TestEffect.Third t -> "third:" + t.flag();
            };
        };

        // 1. null dispatcher rejected cleanly
        StepResult<String, TestEffect> validStep =
                StepResult.of("s1", new TestEffect.First(1), "valid");
        assertThatThrownBy(() -> TemporalEffectRunner.dispatchAll(validStep, null))
                .as("dispatchAll must reject null dispatcher")
                .isInstanceOfAny(NullPointerException.class, IllegalArgumentException.class);

        Deque<TestEffect> validQueue = new ArrayDeque<>(List.of(new TestEffect.First(1)));
        assertThatThrownBy(() -> TemporalEffectRunner.dispatchQueue(validQueue, null))
                .as("dispatchQueue must reject null dispatcher")
                .isInstanceOfAny(NullPointerException.class, IllegalArgumentException.class);

        // 2. StepResult.disabled() and null StepResult dispatch 0 effects and return empty list
        assertThat(TemporalEffectRunner.dispatchAll(StepResult.<String, TestEffect>disabled(), countingDispatcher))
                .isEmpty();
        assertThat(TemporalEffectRunner.dispatchAll((StepResult<String, TestEffect>) null, countingDispatcher))
                .isEmpty();
        assertThat(callCount.get()).isZero();

        // 3. StepResult containing a null effect is rejected cleanly
        List<TestEffect> listWithNull = Arrays.asList(new TestEffect.First(1), null);
        StepResult<String, TestEffect> stepWithNullEffect =
                new StepResult<>("s1", listWithNull, "contains null effect", false);
        assertThatThrownBy(() -> TemporalEffectRunner.dispatchAll(stepWithNullEffect, countingDispatcher))
                .as("StepResult containing null effect must throw NPE or IAE")
                .isInstanceOfAny(NullPointerException.class, IllegalArgumentException.class);

        Deque<TestEffect> queueWithNull = new LinkedList<>();
        queueWithNull.add(new TestEffect.First(1));
        queueWithNull.add(null);
        assertThatThrownBy(() -> TemporalEffectRunner.dispatchQueue(queueWithNull, countingDispatcher))
                .as("Deque containing null effect must throw NPE or IAE")
                .isInstanceOfAny(NullPointerException.class, IllegalArgumentException.class);

        // 4. Exception thrown by dispatcher propagates cleanly without suppression and stops dispatch
        List<String> executedBeforeBoom = new ArrayList<>();
        EffectDispatcher<TestEffect, String> failingDispatcher = effect -> switch (effect) {
            case TestEffect.First f -> {
                executedBeforeBoom.add("first:" + f.id());
                yield "ok";
            }
            case TestEffect.Second s -> throw new IllegalStateException("dispatcher-boom:" + s.label());
            case TestEffect.Third t -> {
                executedBeforeBoom.add("third:" + t.flag());
                yield "should-not-run";
            }
        };

        StepResult<String, TestEffect> failingStep = StepResult.of(
                "s-fail",
                List.of(
                        new TestEffect.First(7),
                        new TestEffect.Second("halt"),
                        new TestEffect.Third(true)),
                "fail on second");
        assertThatThrownBy(() -> TemporalEffectRunner.dispatchAll(failingStep, failingDispatcher))
                .isInstanceOf(IllegalStateException.class)
                .hasMessage("dispatcher-boom:halt");
        assertThat(executedBeforeBoom).containsExactly("first:7");

        executedBeforeBoom.clear();
        Deque<TestEffect> failingQueue = new ArrayDeque<>(List.of(
                new TestEffect.First(8),
                new TestEffect.Second("halt-q"),
                new TestEffect.Third(false)));
        assertThatThrownBy(() -> TemporalEffectRunner.dispatchQueue(failingQueue, failingDispatcher))
                .isInstanceOf(IllegalStateException.class)
                .hasMessage("dispatcher-boom:halt-q");
        assertThat(executedBeforeBoom).containsExactly("first:8");
    }
}
