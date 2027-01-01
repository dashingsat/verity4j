package io.verity4j.core.purity.fixtures.custom_base_impure_clock;

import io.verity4j.core.annotation.Action;
import io.verity4j.core.annotation.InitialState;
import io.verity4j.core.annotation.VerifiedWorkflow;
import io.verity4j.core.effect.Effect;
import io.verity4j.core.effect.StepResult;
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
