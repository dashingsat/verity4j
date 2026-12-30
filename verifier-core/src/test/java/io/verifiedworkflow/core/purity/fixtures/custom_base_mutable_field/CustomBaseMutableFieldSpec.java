package io.verifiedworkflow.core.purity.fixtures.custom_base_mutable_field;

import io.verifiedworkflow.core.annotation.Action;
import io.verifiedworkflow.core.annotation.InitialState;
import io.verifiedworkflow.core.annotation.VerifiedWorkflow;
import io.verifiedworkflow.core.effect.Effect;
import io.verifiedworkflow.core.effect.StepResult;

@VerifiedWorkflow(name = "CustomBaseMutableFieldSpec")
public class CustomBaseMutableFieldSpec {

    private int mutableCounter = 0;

    public record State(int value) {}

    @InitialState
    public State initial() {
        return new State(0);
    }

    @Action
    public StepResult<State, Effect> bump(State s) {
        mutableCounter++;
        return StepResult.of(new State(s.value() + mutableCounter), "mutable");
    }
}
