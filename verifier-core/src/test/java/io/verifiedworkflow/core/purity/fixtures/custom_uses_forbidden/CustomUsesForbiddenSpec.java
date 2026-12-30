package io.verifiedworkflow.core.purity.fixtures.custom_uses_forbidden;

import io.verifiedworkflow.core.annotation.Action;
import io.verifiedworkflow.core.annotation.InitialState;
import io.verifiedworkflow.core.annotation.VerifiedWorkflow;
import io.verifiedworkflow.core.effect.Effect;
import io.verifiedworkflow.core.effect.StepResult;
import io.verifiedworkflow.core.purity.fixtures.custom_forbidden_framework.ForbiddenService;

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
