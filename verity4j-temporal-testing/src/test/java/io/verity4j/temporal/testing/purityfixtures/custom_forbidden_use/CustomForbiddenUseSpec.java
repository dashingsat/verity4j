package io.verity4j.temporal.testing.purityfixtures.custom_forbidden_use;

import io.verity4j.core.annotation.Action;
import io.verity4j.core.annotation.InitialState;
import io.verity4j.core.annotation.VerifiedWorkflow;
import io.verity4j.core.effect.Effect;
import io.verity4j.core.effect.StepResult;
import io.verity4j.temporal.testing.purityfixtures.custom_forbidden.CustomForbiddenService;

@VerifiedWorkflow(name = "CustomForbiddenUseSpec")
public class CustomForbiddenUseSpec {

    public record ServiceState(String result) {}

    @InitialState
    public ServiceState initial() {
        return new ServiceState("init");
    }

    @Action
    public StepResult<ServiceState, Effect> invoke(ServiceState s) {
        return StepResult.of(new ServiceState(CustomForbiddenService.call()), "called");
    }
}
