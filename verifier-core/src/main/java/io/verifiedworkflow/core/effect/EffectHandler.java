package io.verifiedworkflow.core.effect;

@FunctionalInterface
public interface EffectHandler<E extends Effect> {
    void handle(E effect);
}
