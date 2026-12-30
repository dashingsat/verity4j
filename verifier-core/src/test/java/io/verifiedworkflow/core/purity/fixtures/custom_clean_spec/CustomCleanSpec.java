package io.verifiedworkflow.core.purity.fixtures.custom_clean_spec;

import io.verifiedworkflow.core.annotation.Action;
import io.verifiedworkflow.core.annotation.InitialState;
import io.verifiedworkflow.core.annotation.VerifiedWorkflow;
import io.verifiedworkflow.core.effect.Effect;
import io.verifiedworkflow.core.effect.StepResult;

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
