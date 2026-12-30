package io.verifiedworkflow.core.engine;

import io.verifiedworkflow.core.annotation.Fairness;
import io.verifiedworkflow.core.effect.Effect;
import java.util.List;

public record TransitionEdge<S>(
        int fromId,
        int toId,
        S fromState,
        S toState,
        String actionName,
        List<Object> args,
        String fairGroup,
        List<? extends Effect> effects,
        String note,
        Fairness fairness) {

    /** Convenience 9-arg constructor (infers Fairness.WEAK when fairGroup is non-null). */
    public TransitionEdge(
            int fromId,
            int toId,
            S fromState,
            S toState,
            String actionName,
            List<Object> args,
            String fairGroup,
            List<? extends Effect> effects,
            String note) {
        this(
                fromId,
                toId,
                fromState,
                toState,
                actionName,
                args,
                fairGroup,
                effects,
                note,
                fairGroup != null && !fairGroup.isEmpty() ? Fairness.WEAK : Fairness.NONE);
    }
}
