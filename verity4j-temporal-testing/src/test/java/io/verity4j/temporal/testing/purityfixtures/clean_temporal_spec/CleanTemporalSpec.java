package io.verity4j.temporal.testing.purityfixtures.clean_temporal_spec;

import io.verity4j.core.annotation.Action;
import io.verity4j.core.annotation.InitialState;
import io.verity4j.core.annotation.VerifiedWorkflow;
import io.verity4j.core.effect.Effect;
import io.verity4j.core.effect.StepResult;
import java.util.Set;

@VerifiedWorkflow(name = "CleanTemporalSpec")
public class CleanTemporalSpec {

    private static final Set<String> VALID_MODES = Set.of("open", "closed");

    public record CleanState(String mode) {}

    @InitialState
    public CleanState initial() {
        return new CleanState("open");
    }

    @Action
    public StepResult<CleanState, Effect> close(CleanState s) {
        if ("closed".equals(s.mode()) || !VALID_MODES.contains("closed")) {
            return StepResult.disabled();
        }
        return StepResult.of(new CleanState("closed"), "closed");
    }
}
