package io.verity4j.core.purity.fixtures.custom_base_impure_io;

import io.verity4j.core.annotation.Action;
import io.verity4j.core.annotation.InitialState;
import io.verity4j.core.annotation.VerifiedWorkflow;
import io.verity4j.core.effect.Effect;
import io.verity4j.core.effect.StepResult;
import java.io.File;

@VerifiedWorkflow(name = "CustomBaseImpureIoSpec")
public class CustomBaseImpureIoSpec {

    public record State(String path) {}

    @InitialState
    public State initial() {
        return new State("");
    }

    @Action
    public StepResult<State, Effect> touch(State s) {
        File f = new File("tmp.txt");
        return StepResult.of(new State(f.getName()), "impure-io");
    }
}
