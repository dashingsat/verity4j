package io.verity4j.core.purity.fixtures.custom_clean_spec;

import io.verity4j.core.annotation.Action;
import io.verity4j.core.annotation.InitialState;
import io.verity4j.core.annotation.VerifiedWorkflow;
import io.verity4j.core.effect.Effect;
import io.verity4j.core.effect.StepResult;

@VerifiedWorkflow(name = "CustomCleanSpec")
public class CustomCleanSpec {

    public sealed interface CustomEffect extends Effect {
        record Done() implements CustomEffect {}
    }

    public record State(int step) {}

    @InitialState
    public State initial() {
        return new State(0);
    }

    @Action
    public StepResult<State, CustomEffect> advance(State s) {
        return s.step() == 0
                ? StepResult.of(new State(1), new CustomEffect.Done(), "done")
                : StepResult.disabled();
    }
}
