package io.verity4j.core.purity.fixtures.b1_clean_stateless_delegate;

import io.verity4j.core.annotation.Action;
import io.verity4j.core.annotation.InitialState;
import io.verity4j.core.annotation.VerifiedWorkflow;
import io.verity4j.core.effect.Effect;
import io.verity4j.core.effect.StepResult;

@VerifiedWorkflow(name = "CleanStatelessDelegate")
public class CleanStatelessDelegateSpec {

    private final CleanHelper delegate = new CleanHelper();

    public record CountState(int count) {}

    @InitialState
    public CountState initial() {
        return new CountState(0);
    }

    @Action
    public StepResult<CountState, Effect> advance(CountState s) {
        int next = delegate.nextStep(s.count());
        if (next == s.count()) {
            return StepResult.disabled();
        }
        return StepResult.of(new CountState(next), "advance");
    }
}
