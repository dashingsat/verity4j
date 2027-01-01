package io.verity4j.core.property;

import io.verity4j.core.internal.StateImmutabilityValidator;
import java.security.SecureRandom;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;

/**
 * Configuration options for Tier-2 stateful property exploration via {@link PropertyExplorer}.
 */
public record PropertyOptions(
        int trials,
        int maxStepsPerTrial,
        long seed,
        boolean shrinkOnFailure,
        int maxShrinkIterations,
        Set<Class<?>> allowedValueTypes,
        Map<Class<?>, ArbitraryGenerator<?>> customGenerators) {

    private static final SecureRandom RANDOM_SEED_SOURCE = new SecureRandom();

    public PropertyOptions {
        if (allowedValueTypes == null) {
            allowedValueTypes = Set.of();
        } else {
            StateImmutabilityValidator.validateAllowedValueTypes(allowedValueTypes);
            allowedValueTypes = Set.copyOf(allowedValueTypes);
        }
        if (customGenerators == null) {
            customGenerators = Map.of();
        } else {
            for (Map.Entry<Class<?>, ArbitraryGenerator<?>> entry : customGenerators.entrySet()) {
                if (entry.getKey() == null || entry.getValue() == null) {
                    throw new IllegalArgumentException(
                            "customGenerators must not contain null keys or null generators");
                }
            }
            customGenerators = Map.copyOf(customGenerators);
        }
    }

    /** Backward-compatible 5-arg constructor with empty {@code allowedValueTypes} and {@code customGenerators}. */
    public PropertyOptions(
            int trials,
            int maxStepsPerTrial,
            long seed,
            boolean shrinkOnFailure,
            int maxShrinkIterations) {
        this(trials, maxStepsPerTrial, seed, shrinkOnFailure, maxShrinkIterations, Set.of(), Map.of());
    }

    /** Backward-compatible 6-arg constructor with empty {@code customGenerators}. */
    public PropertyOptions(
            int trials,
            int maxStepsPerTrial,
            long seed,
            boolean shrinkOnFailure,
            int maxShrinkIterations,
            Set<Class<?>> allowedValueTypes) {
        this(trials, maxStepsPerTrial, seed, shrinkOnFailure, maxShrinkIterations, allowedValueTypes, Map.of());
    }

    public static PropertyOptions defaults() {
        return new PropertyOptions(200, 40, 42L, true, 500, Set.of(), Map.of());
    }

    public PropertyOptions withTrials(int trials) {
        return new PropertyOptions(
                trials,
                maxStepsPerTrial,
                seed,
                shrinkOnFailure,
                maxShrinkIterations,
                allowedValueTypes,
                customGenerators);
    }

    public PropertyOptions withMaxStepsPerTrial(int maxStepsPerTrial) {
        return new PropertyOptions(
                trials,
                maxStepsPerTrial,
                seed,
                shrinkOnFailure,
                maxShrinkIterations,
                allowedValueTypes,
                customGenerators);
    }

    public PropertyOptions withSeed(long seed) {
        return new PropertyOptions(
                trials,
                maxStepsPerTrial,
                seed,
                shrinkOnFailure,
                maxShrinkIterations,
                allowedValueTypes,
                customGenerators);
    }

    /** Returns a copy with a fresh high-entropy random seed drawn from {@link SecureRandom}. */
    public PropertyOptions withRandomSeed() {
        return withSeed(RANDOM_SEED_SOURCE.nextLong());
    }

    public PropertyOptions withShrinkOnFailure(boolean shrinkOnFailure) {
        return new PropertyOptions(
                trials,
                maxStepsPerTrial,
                seed,
                shrinkOnFailure,
                maxShrinkIterations,
                allowedValueTypes,
                customGenerators);
    }

    public PropertyOptions withMaxShrinkIterations(int maxShrinkIterations) {
        return new PropertyOptions(
                trials,
                maxStepsPerTrial,
                seed,
                shrinkOnFailure,
                maxShrinkIterations,
                allowedValueTypes,
                customGenerators);
    }

    public PropertyOptions withAllowedValueTypes(Class<?>... types) {
        Set<Class<?>> merged = StateImmutabilityValidator.mergeAllowedValueTypes(allowedValueTypes, types);
        return new PropertyOptions(
                trials,
                maxStepsPerTrial,
                seed,
                shrinkOnFailure,
                maxShrinkIterations,
                merged,
                customGenerators);
    }

    /**
     * Registers a custom {@link ArbitraryGenerator} for {@code @Arbitrary} parameters of exact type
     * {@code type}. Repeated registration for the same type uses last-write-wins semantics without
     * mutating this options instance.
     *
     * @param <T> target parameter type
     * @param type exact parameter class to match (non-null)
     * @param generator deterministic generator drawing from {@link ChoiceTape} (non-null)
     * @return a new {@link PropertyOptions} including the registered generator
     */
    public <T> PropertyOptions withGenerator(Class<T> type, ArbitraryGenerator<T> generator) {
        if (type == null) {
            throw new IllegalArgumentException("Generator target type must not be null");
        }
        if (generator == null) {
            throw new IllegalArgumentException("ArbitraryGenerator must not be null");
        }
        Map<Class<?>, ArbitraryGenerator<?>> merged = new LinkedHashMap<>(customGenerators);
        merged.put(type, generator);
        return new PropertyOptions(
                trials,
                maxStepsPerTrial,
                seed,
                shrinkOnFailure,
                maxShrinkIterations,
                allowedValueTypes,
                Map.copyOf(merged));
    }
}
