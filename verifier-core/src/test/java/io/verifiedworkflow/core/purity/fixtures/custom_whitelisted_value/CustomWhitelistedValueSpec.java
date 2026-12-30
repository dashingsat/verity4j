package io.verifiedworkflow.core.purity.fixtures.custom_whitelisted_value;

import io.verifiedworkflow.core.annotation.Action;
import io.verifiedworkflow.core.annotation.InitialState;
import io.verifiedworkflow.core.annotation.VerifiedWorkflow;
import io.verifiedworkflow.core.effect.Effect;
import io.verifiedworkflow.core.effect.StepResult;
import io.verifiedworkflow.core.purity.fixtures.custom_forbidden_framework.AllowedValue;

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
