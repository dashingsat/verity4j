package io.verifiedworkflow.core.engine;

import java.util.List;
import java.util.stream.Collectors;

public record ExecutionTrace<S>(S initialState, List<TraceStep<S>> steps) {

    public S finalState() {
        return steps == null || steps.isEmpty() ? initialState : steps.get(steps.size() - 1).resultingState();
    }

    public boolean hasAction(String name) {
        if (steps == null || name == null) {
            return false;
        }
        return steps.stream().anyMatch(s -> name.equals(s.actionName()));
    }

    public String prettyPrint() {
        StringBuilder sb = new StringBuilder();
        sb.append("Initial: ").append(initialState).append('\n');
        if (steps == null || steps.isEmpty()) {
            sb.append("  (0 steps)\n");
            return sb.toString();
        }
        for (int i = 0; i < steps.size(); i++) {
            TraceStep<S> step = steps.get(i);
            sb.append("  [").append(i + 1).append("] ").append(step.actionName());
            if (step.args() != null && !step.args().isEmpty()) {
                String argStr = step.args().stream()
                        .map(String::valueOf)
                        .collect(Collectors.joining(", "));
                sb.append('(').append(argStr).append(')');
            } else {
                sb.append("()");
            }
            sb.append(" -> ").append(step.resultingState());
            if (step.note() != null && !step.note().isEmpty()) {
                sb.append("  // ").append(step.note());
            }
            if (step.effects() != null && !step.effects().isEmpty()) {
                sb.append("  effects=").append(step.effects());
            }
            sb.append('\n');
        }
        return sb.toString();
    }
}
