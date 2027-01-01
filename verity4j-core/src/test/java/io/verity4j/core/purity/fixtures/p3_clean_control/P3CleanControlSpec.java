package io.verity4j.core.purity.fixtures.p3_clean_control;

import io.verity4j.core.annotation.Action;
import io.verity4j.core.annotation.InitialState;
import io.verity4j.core.annotation.VerifiedWorkflow;
import io.verity4j.core.effect.Effect;
import io.verity4j.core.effect.StepResult;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Set;

@VerifiedWorkflow(name = "P3CleanControl")
public class P3CleanControlSpec {

    public record CleanRecordState(int count, Instant timestamp, List<String> tags, Map<String, Integer> scores) {
        public CleanRecordState {
            if (count < 0) {
                throw new IllegalArgumentException("count must be >= 0");
            }
            tags = List.copyOf(tags);
            scores = Map.copyOf(scores);
        }
    }

    @InitialState
    public CleanRecordState initial() {
        return new CleanRecordState(0, Instant.EPOCH, List.of("init"), Map.of("k", 1));
    }

    @Action(name = "advance")
    public StepResult<CleanRecordState, Effect> advance(CleanRecordState state) {
        int[] src = {state.count(), Math.max(1, state.count() + 1)};
        int[] dst = new int[2];
        System.arraycopy(src, 0, dst, 0, src.length);
        Set<String> allowed = Set.of("init", "next");
        if (!allowed.contains("next")) {
            return StepResult.disabled();
        }
        return StepResult.of(
                new CleanRecordState(dst[1], state.timestamp().plusSeconds(5), List.of("init", "next"), Map.of("k", dst[1])),
                "advanced");
    }
}
