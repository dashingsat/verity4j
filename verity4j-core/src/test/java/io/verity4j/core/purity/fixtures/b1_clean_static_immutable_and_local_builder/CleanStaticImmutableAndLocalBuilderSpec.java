package io.verity4j.core.purity.fixtures.b1_clean_static_immutable_and_local_builder;

import io.verity4j.core.annotation.Action;
import io.verity4j.core.annotation.InitialState;
import io.verity4j.core.annotation.VerifiedWorkflow;
import io.verity4j.core.effect.Effect;
import io.verity4j.core.effect.StepResult;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

@VerifiedWorkflow(name = "CleanStaticImmutableAndLocalBuilder")
public class CleanStaticImmutableAndLocalBuilderSpec {

    private static final Set<String> ALLOWED_TAGS = Set.of("alpha", "beta");
    private static final List<Integer> STAGES = List.of(1, 2);
    private static final Map<String, Integer> LIMITS = Map.of("max", 2);

    public sealed interface LocalEffect extends Effect {
        record Added(String tag) implements LocalEffect {}
    }

    public record TagState(Set<String> tags) {}

    @InitialState
    public TagState initial() {
        return new TagState(Set.of());
    }

    @Action
    public StepResult<TagState, LocalEffect> addBeta(TagState s) {
        if (s.tags().contains("beta") || s.tags().size() >= LIMITS.get("max")) {
            return StepResult.disabled();
        }
        Set<String> next = new HashSet<>(s.tags());
        if (ALLOWED_TAGS.contains("beta") && STAGES.contains(1)) {
            next.add("beta");
        }
        return StepResult.of(new TagState(Set.copyOf(next)), new LocalEffect.Added("beta"), "add-beta");
    }
}
