package io.verifiedworkflow.temporal;

import io.verifiedworkflow.core.effect.Effect;
import io.verifiedworkflow.core.effect.EffectDispatcher;
import io.verifiedworkflow.core.effect.StepResult;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Deque;
import java.util.List;
import java.util.Objects;

/**
 * Blood-inspired Temporal effect runner dispatching every Effect emitted by StepResult.effects()
 * in FIFO order through an exhaustive EffectDispatcher.
 */
public final class TemporalEffectRunner {

    private TemporalEffectRunner() {}

    public static <S, E extends Effect, R> List<R> dispatchAll(
            StepResult<S, E> result,
            EffectDispatcher<E, R> dispatcher) {
        Objects.requireNonNull(dispatcher, "dispatcher must not be null");
        if (result == null
                || result.isDisabled()
                || result.effects() == null
                || result.effects().isEmpty()) {
            return List.of();
        }
        List<E> effects = result.effects();
        List<R> results = new ArrayList<>(effects.size());
        for (E effect : effects) {
            Objects.requireNonNull(effect, "effect must not be null");
            results.add(dispatcher.dispatch(effect));
        }
        return Collections.unmodifiableList(results);
    }

    public static <E extends Effect, R> List<R> dispatchQueue(
            Deque<E> pendingEffects,
            EffectDispatcher<E, R> dispatcher) {
        Objects.requireNonNull(pendingEffects, "pendingEffects must not be null");
        Objects.requireNonNull(dispatcher, "dispatcher must not be null");
        if (pendingEffects.isEmpty()) {
            return List.of();
        }
        List<R> results = new ArrayList<>();
        while (!pendingEffects.isEmpty()) {
            E effect = pendingEffects.removeFirst();
            Objects.requireNonNull(effect, "effect must not be null");
            results.add(dispatcher.dispatch(effect));
        }
        return Collections.unmodifiableList(results);
    }
}
