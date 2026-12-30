package io.verifiedworkflow.core.purity.fixtures.custom_base_impure_clock;

import io.verifiedworkflow.core.annotation.Action;
import io.verifiedworkflow.core.annotation.InitialState;
import io.verifiedworkflow.core.annotation.VerifiedWorkflow;
import io.verifiedworkflow.core.effect.Effect;
import io.verifiedworkflow.core.effect.StepResult;
import java.time.Instant;

@VerifiedWorkflow(name = "CustomBaseImpureClockSpec")
public class CustomBaseImpureClockSpec {

    public record State(Instant at) {}

    @InitialState
    public State initial() {
        return new State(Instant.EPOCH);
    }

    @Action
    public StepResult<State, Effect> stamp(State s) {
        return StepResult.of(new State(Instant.now()), "impure-clock");
    }
}
