package io.verity4j.core.purity.fixtures.clean_value_types;

import io.verity4j.core.annotation.Action;
import io.verity4j.core.annotation.InitialState;
import io.verity4j.core.annotation.VerifiedWorkflow;
import io.verity4j.core.effect.Effect;
import io.verity4j.core.effect.StepResult;
import java.time.Duration;
import java.time.Instant;

@VerifiedWorkflow(name = "CleanValueTypesSpec")
public class CleanValueTypesSpec {

    public sealed interface ValueEffect extends Effect {
        record Scheduled(Duration delay) implements ValueEffect {}
    }

    public record ValueState(long epochMillis, int score) {}

    @InitialState
    public ValueState initial() {
        Instant fixed = Instant.ofEpochMilli(1_000L).plus(Duration.ofSeconds(5));
        return new ValueState(fixed.toEpochMilli(), Math.max(0, Math.min(10, 5)));
    }

    @Action
    public StepResult<ValueState, ValueEffect> bump(ValueState s) {
        Duration timeout = Duration.ofSeconds(5);
        long nextMillis = Instant.ofEpochMilli(s.epochMillis()).plus(timeout).toEpochMilli();
        return StepResult.of(
                new ValueState(nextMillis, Math.min(10, s.score() + 1)),
                new ValueEffect.Scheduled(timeout),
                "bumped");
    }
}
