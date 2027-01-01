package io.verity4j.core.engine;

import io.verity4j.core.effect.Effect;
import io.verity4j.core.effect.ObservedStep;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Objects;

/**
 * Verifies observed runtime workflow traces against an exhaustively model-checked
 * {@link StateGraph}, checking state transitions, emitted {@link Effect} sequences,
 * and (optionally) exact typed action arguments with full joint {@code @Symmetric}
 * permutation soundness.
 */
public final class TraceConformanceVerifier {

    private TraceConformanceVerifier() {}

    public record ConformanceResult(boolean valid, int validatedSteps, String message) {}

    /**
     * Verifies an observed runtime trace against {@code graph} using
     * {@link ConformanceOptions#defaults()} (state transitions and emitted effects verified;
     * action arguments not verified).
     */
    public static <S> ConformanceResult verify(
            StateGraph<S> graph,
            S initialState,
            List<ObservedStep<S>> steps) {
        return verify(graph, initialState, steps, ConformanceOptions.defaults());
    }

    /**
     * Verifies an observed runtime trace against {@code graph} using the specified
     * {@link ConformanceOptions}.
     *
     * @throws IllegalArgumentException if {@code graph} or {@code options} is {@code null}
     */
    public static <S> ConformanceResult verify(
            StateGraph<S> graph,
            S initialState,
            List<ObservedStep<S>> steps,
            ConformanceOptions options) {
        if (graph == null) {
            throw new IllegalArgumentException("graph must not be null");
        }
        if (options == null) {
            throw new IllegalArgumentException("options must not be null");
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

        S rawPrev = initialState;
        S currentCanonical = normalizedInitial;

        for (int i = 0; i < steps.size(); i++) {
            ObservedStep<S> step = steps.get(i);
            if (step == null) {
                return new ConformanceResult(false, i, "Step " + i + ": observed step is null");
            }

            Integer currentId = graph.stateIds().get(currentCanonical);
            if (currentId == null) {
                return new ConformanceResult(
                        false,
                        i,
                        "Step " + i + ": current state " + rawPrev
                                + " does not exist in verified StateGraph");
            }

            List<TransitionEdge<S>> outgoing = graph.outgoing(currentId);
            List<TransitionEdge<S>> stateActionCandidates = new ArrayList<>();
            boolean matched = false;

            for (TransitionEdge<S> edge : outgoing) {
                if (!Objects.equals(edge.actionName(), step.actionName())) {
                    continue;
                }

                List<? extends Effect> edgeEffects =
                        edge.effects() == null ? List.of() : edge.effects();
                List<Object> edgeArgs = edge.args() == null ? List.of() : edge.args();

                if (!useSymmetry) {
                    if (!Objects.equals(edge.toState(), step.resultingState())) {
                        continue;
                    }
                    stateActionCandidates.add(edge);
                    boolean effectsOk = !options.verifyEffects()
                            || Objects.equals(edgeEffects, step.emittedEffects());
                    boolean argsOk = !options.verifyArgs()
                            || Objects.equals(edgeArgs, step.args());
                    if (effectsOk && argsOk) {
                        matched = true;
                        break;
                    }
                } else {
                    S rawToState = graph.rawToState(edge);
                    List<Object> obsStates = Arrays.asList(rawPrev, step.resultingState());
                    List<Object> expStates = Arrays.asList(edge.fromState(), rawToState);
                    if (!canonicalizer.matchesUnderSymmetry(obsStates, expStates)) {
                        continue;
                    }
                    stateActionCandidates.add(edge);

                    if (!options.verifyEffects() && !options.verifyArgs()) {
                        matched = true;
                        break;
                    }

                    List<Object> obsJoint = new ArrayList<>(4);
                    List<Object> expJoint = new ArrayList<>(4);
                    obsJoint.add(rawPrev);
                    expJoint.add(edge.fromState());
                    obsJoint.add(step.resultingState());
                    expJoint.add(rawToState);
                    if (options.verifyEffects()) {
                        obsJoint.add(step.emittedEffects());
                        expJoint.add(edgeEffects);
                    }
                    if (options.verifyArgs()) {
                        obsJoint.add(step.args());
                        expJoint.add(edgeArgs);
                    }
                    if (canonicalizer.matchesUnderSymmetry(obsJoint, expJoint)) {
                        matched = true;
                        break;
                    }
                }
            }

            if (!matched) {
                if (stateActionCandidates.isEmpty()) {
                    return new ConformanceResult(
                            false,
                            i,
                            "Step " + i + ": no verified edge for action '" + step.actionName()
                                    + "' transitioning from " + rawPrev + " to " + step.resultingState());
                }
                return new ConformanceResult(
                        false,
                        i,
                        formatCandidateMismatch(i, rawPrev, step, stateActionCandidates, options));
            }

            rawPrev = step.resultingState();
            currentCanonical = (useSymmetry && step.resultingState() != null)
                    ? canonicalizer.canonicalize(step.resultingState())
                    : step.resultingState();
        }

        return new ConformanceResult(
                true, steps.size(), "Valid trace (" + steps.size() + " steps verified)");
    }

    private static <S> String formatCandidateMismatch(
            int stepIndex,
            S rawPrev,
            ObservedStep<S> step,
            List<TransitionEdge<S>> candidates,
            ConformanceOptions options) {
        StringBuilder sb = new StringBuilder();
        sb.append("Step ")
                .append(stepIndex)
                .append(": action '")
                .append(step.actionName())
                .append("' matched state transition (")
                .append(rawPrev)
                .append(" -> ")
                .append(step.resultingState())
                .append(") on ")
                .append(candidates.size())
                .append(" candidate edge(s), but failed verification: ");

        boolean appendedSection = false;
        if (options.verifyEffects()) {
            List<List<? extends Effect>> expectedEffects = new ArrayList<>(candidates.size());
            for (TransitionEdge<S> edge : candidates) {
                expectedEffects.add(edge.effects() == null ? List.of() : edge.effects());
            }
            sb.append("expected effects ");
            if (expectedEffects.size() == 1) {
                sb.append(expectedEffects.get(0));
            } else {
                sb.append("one of ").append(expectedEffects);
            }
            sb.append(" but observed ").append(step.emittedEffects());
            appendedSection = true;
        }

        if (options.verifyArgs()) {
            if (appendedSection) {
                sb.append("; ");
            }
            List<List<Object>> expectedArgs = new ArrayList<>(candidates.size());
            for (TransitionEdge<S> edge : candidates) {
                expectedArgs.add(edge.args() == null ? List.of() : edge.args());
            }
            sb.append("expected args ");
            if (expectedArgs.size() == 1) {
                sb.append(expectedArgs.get(0));
            } else {
                sb.append("one of ").append(expectedArgs);
            }
            sb.append(" but observed ").append(step.args());
        }

        return sb.toString();
    }
}
