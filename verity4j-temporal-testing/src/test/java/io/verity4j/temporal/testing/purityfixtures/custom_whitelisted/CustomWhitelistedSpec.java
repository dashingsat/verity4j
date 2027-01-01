package io.verity4j.temporal.testing.purityfixtures.custom_whitelisted;

import io.verity4j.core.annotation.Action;
import io.verity4j.core.annotation.InitialState;
import io.verity4j.core.annotation.VerifiedWorkflow;
import io.verity4j.core.effect.Effect;
import io.verity4j.core.effect.StepResult;
import io.verity4j.temporal.testing.purityfixtures.custom_forbidden.CustomAllowedValue;

@VerifiedWorkflow(name = "CustomWhitelistedSpec")
public class CustomWhitelistedSpec {

    public record ValueState(CustomAllowedValue value) {}

    @InitialState
    public ValueState initial() {
        return new ValueState(new CustomAllowedValue("init"));
    }

    @Action
    public StepResult<ValueState, Effect> update(ValueState s) {
        return StepResult.of(new ValueState(new CustomAllowedValue("done")), "updated");
    }
}
