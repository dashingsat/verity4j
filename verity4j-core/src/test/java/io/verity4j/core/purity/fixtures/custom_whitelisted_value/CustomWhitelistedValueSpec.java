package io.verity4j.core.purity.fixtures.custom_whitelisted_value;

import io.verity4j.core.annotation.Action;
import io.verity4j.core.annotation.InitialState;
import io.verity4j.core.annotation.VerifiedWorkflow;
import io.verity4j.core.effect.Effect;
import io.verity4j.core.effect.StepResult;
import io.verity4j.core.purity.fixtures.custom_forbidden_framework.AllowedValue;

@VerifiedWorkflow(name = "CustomWhitelistedValueSpec")
public class CustomWhitelistedValueSpec {

    public sealed interface ValueEffect extends Effect {
        record Recorded(AllowedValue value) implements ValueEffect {}
    }

    public record State(AllowedValue current) {}

    @InitialState
    public State initial() {
        return new State(new AllowedValue("init"));
    }

    @Action
    public StepResult<State, ValueEffect> update(State s) {
        AllowedValue next = new AllowedValue("done");
        return StepResult.of(new State(next), new ValueEffect.Recorded(next), "updated");
    }
}
