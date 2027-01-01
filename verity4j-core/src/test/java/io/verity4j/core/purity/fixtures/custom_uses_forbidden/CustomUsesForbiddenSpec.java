package io.verity4j.core.purity.fixtures.custom_uses_forbidden;

import io.verity4j.core.annotation.Action;
import io.verity4j.core.annotation.InitialState;
import io.verity4j.core.annotation.VerifiedWorkflow;
import io.verity4j.core.effect.Effect;
import io.verity4j.core.effect.StepResult;
import io.verity4j.core.purity.fixtures.custom_forbidden_framework.ForbiddenService;

@VerifiedWorkflow(name = "CustomUsesForbiddenSpec")
public class CustomUsesForbiddenSpec {

    public record State(String result) {}

    @InitialState
    public State initial() {
        return new State("init");
    }

    @Action
    public StepResult<State, Effect> callForbidden(State s) {
        return StepResult.of(new State(ForbiddenService.invokeExternal(s.result())), "forbidden");
    }
}
