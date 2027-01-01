package io.verity4j.core.purity.fixtures.custom_base_mutable_field;

import io.verity4j.core.annotation.Action;
import io.verity4j.core.annotation.InitialState;
import io.verity4j.core.annotation.VerifiedWorkflow;
import io.verity4j.core.effect.Effect;
import io.verity4j.core.effect.StepResult;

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
