package io.verifiedworkflow.core.engine;

import io.verifiedworkflow.core.effect.Effect;
import java.util.List;
import java.util.Map;
import java.util.Set;

public record VerificationReport<S>(
        String workflowName,
        boolean passed,
        int distinctStates,
        int totalTransitions,
        int maxDepth,
        long elapsedMs,
        List<Violation> violations,
        Map<String, ExecutionTrace<S>> goalTraces,
        StateGraph<S> graph) {

    public String graphFingerprint() {
        return graph == null ? "" : graph.fingerprint();
    }

    public Set<Class<? extends Effect>> emittedEffectTypes() {
        return graph == null ? Set.of() : graph.emittedEffectTypes();
    }

    public Set<Class<? extends Effect>> deadEffectTypes() {
        return graph == null ? Set.of() : graph.deadEffectTypes();
    }

    public void assertPassed() {
        if (passed) {
            return;
        }
        StringBuilder sb = new StringBuilder();
        sb.append("Verification FAILED for workflow '").append(workflowName).append("': ")
                .append(violations == null ? 0 : violations.size())
                .append(" violation(s) found (")
                .append(distinctStates).append(" distinct states, ")
                .append(totalTransitions).append(" transitions, ")
                .append(elapsedMs).append(" ms)\n");
        if (violations != null) {
            for (int i = 0; i < violations.size(); i++) {
                Violation v = violations.get(i);
                sb.append("\n--- Violation #").append(i + 1)
                        .append(" [").append(v.kind()).append("] ")
                        .append(v.propertyName()).append(" ---\n");
                sb.append(v.message()).append('\n');
                if (v.prefix() != null) {
                    sb.append("Counterexample prefix:\n").append(v.prefix().prettyPrint());
                }
                if (v.cycle() != null && !v.cycle().isEmpty()) {
                    sb.append("Cycle:\n");
                    for (int c = 0; c < v.cycle().size(); c++) {
                        TraceStep<?> step = v.cycle().get(c);
                        sb.append("  (loop ").append(c + 1).append(") ")
                                .append(step.actionName())
                                .append(step.args() == null || step.args().isEmpty() ? "()" : step.args())
                                .append(" -> ").append(step.resultingState());
                        if (step.note() != null && !step.note().isEmpty()) {
                            sb.append("  // ").append(step.note());
                        }
                        sb.append('\n');
                    }
                }
            }
        }
        throw new AssertionError(sb.toString());
    }

    public String summary() {
        int vCount = violations == null ? 0 : violations.size();
        int gCount = goalTraces == null ? 0 : goalTraces.size();
        return String.format(
                "%s: %s | states=%d | transitions=%d | maxDepth=%d | goals=%d | violations=%d | elapsed=%dms",
                workflowName,
                passed ? "PASSED" : "FAILED",
                distinctStates,
                totalTransitions,
                maxDepth,
                gCount,
                vCount,
                elapsedMs);
    }
}
