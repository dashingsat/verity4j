package io.verifiedworkflow.core.engine;

import java.util.List;
import java.util.Objects;

public final class TraceConformanceVerifier {

    private TraceConformanceVerifier() {}

    public record ConformanceResult(boolean valid, int validatedSteps, String message) {}

    public static <S> ConformanceResult verify(
            StateGraph<S> graph,
            S initialState,
            List<ObservedStep<S>> steps) {
        if (graph == null) {
            throw new IllegalArgumentException("graph must not be null");
        }
        SymmetryCanonicalizer<S> canonicalizer = graph.canonicalizer();
        boolean useSymmetry = canonicalizer != null && canonicalizer.hasSymmetry();

        S normalizedInitial = (useSymmetry && initialState != null)
                ? canonicalizer.canonicalize(initialState)
                : initialState;

        if (normalizedInitial == null || !graph.isInitialState(normalizedInitial)) {
            return new ConformanceResult(
                    false,
                    0,
                    "Step 0 (initial state mismatch): expected one of " + graph.initialStates()
                            + " but observed " + initialState);
        }
        if (steps == null || steps.isEmpty()) {
            return new ConformanceResult(true, 0, "Valid trace (0 steps)");
        }

        S current = normalizedInitial;
        for (int i = 0; i < steps.size(); i++) {
            ObservedStep<S> step = steps.get(i);
            if (step == null) {
                return new ConformanceResult(false, i, "Step " + i + ": observed step is null");
            }
            Integer currentId = graph.stateIds().get(current);
            if (currentId == null) {
                return new ConformanceResult(
                        false,
                        i,
                        "Step " + i + ": current state " + current + " does not exist in verified StateGraph");
            }

            S normalizedTarget = (useSymmetry && step.resultingState() != null)
                    ? canonicalizer.canonicalize(step.resultingState())
                    : step.resultingState();

            List<TransitionEdge<S>> outgoing = graph.outgoing(currentId);
            boolean matched = false;
            for (TransitionEdge<S> edge : outgoing) {
                if (Objects.equals(edge.actionName(), step.actionName())
                        && Objects.equals(edge.toState(), normalizedTarget)) {
                    matched = true;
                    break;
                }
            }
            if (!matched) {
                return new ConformanceResult(
                        false,
                        i,
                        "Step " + i + ": no verified edge for action '" + step.actionName()
                                + "' transitioning from " + current + " to " + step.resultingState());
            }
            current = normalizedTarget;
        }

        return new ConformanceResult(true, steps.size(), "Valid trace (" + steps.size() + " steps verified)");
    }
}
