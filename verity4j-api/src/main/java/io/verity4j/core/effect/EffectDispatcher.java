package io.verity4j.core.effect;

/**
 * Blood-inspired swappable effect dispatcher translating typed Effects into runtime results.
 */
@FunctionalInterface
public interface EffectDispatcher<E extends Effect, R> {
    R dispatch(E effect);
}
