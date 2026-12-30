package io.verifiedworkflow.core.purity.fixtures.clean_stateless_constants;

import io.verifiedworkflow.core.annotation.Action;
import io.verifiedworkflow.core.annotation.InitialState;
import io.verifiedworkflow.core.annotation.VerifiedWorkflow;
import io.verifiedworkflow.core.effect.Effect;
import io.verifiedworkflow.core.effect.StepResult;

@VerifiedWorkflow(name = "CleanStatelessConstantsSpec")
public class CleanStatelessConstantsSpec {

    private static final int MAX_ATTEMPTS = 3;
    private static final String LABEL = "verified";

    public sealed interface NoEffect extends Effect {
        record None() implements NoEffect {}
    }

    public record CounterState(int attempts, String label) {}

    @InitialState
    public CounterState initial() {
        return new CounterState(0, LABEL);
    }

    @Action
    public StepResult<CounterState, NoEffect> retry(CounterState s) {
        if (s.attempts() >= MAX_ATTEMPTS) {
            return StepResult.disabled();
        }
        return StepResult.of(new CounterState(s.attempts() + 1, LABEL), "retry");
    }
}
