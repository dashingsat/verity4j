package io.verifiedworkflow.core.purity.fixtures.clean_spec;

import io.verifiedworkflow.core.annotation.Action;
import io.verifiedworkflow.core.annotation.InitialState;
import io.verifiedworkflow.core.annotation.VerifiedWorkflow;
import io.verifiedworkflow.core.effect.Effect;
import io.verifiedworkflow.core.effect.StepResult;
import java.util.List;
import java.util.Map;
import java.util.Set;

@VerifiedWorkflow(name = "CleanSpec")
public class CleanSpec {

    public sealed interface CleanEffect extends Effect {
        record Emit(String name) implements CleanEffect {}
    }

    public record CleanState(Set<String> tags, List<Integer> steps, Map<String, String> meta) {}

    @InitialState
    public CleanState initial() {
        return new CleanState(Set.of("init"), List.of(0), Map.of("mode", "pure"));
    }

    @Action
    public StepResult<CleanState, CleanEffect> step(CleanState s) {
        return StepResult.of(
                new CleanState(Set.of("done"), List.of(0, 1), Map.of("mode", "pure")),
                new CleanEffect.Emit("done"),
                "done");
    }
}
