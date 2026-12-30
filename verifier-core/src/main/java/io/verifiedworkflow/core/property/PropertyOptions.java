package io.verifiedworkflow.core.property;

public record PropertyOptions(
        int trials,
        int maxStepsPerTrial,
        long seed,
        boolean shrinkOnFailure,
        int maxShrinkIterations) {

    public static PropertyOptions defaults() {
        return new PropertyOptions(200, 40, 42L, true, 500);
    }

    public PropertyOptions withTrials(int trials) {
        return new PropertyOptions(trials, maxStepsPerTrial, seed, shrinkOnFailure, maxShrinkIterations);
    }

    public PropertyOptions withMaxStepsPerTrial(int maxStepsPerTrial) {
        return new PropertyOptions(trials, maxStepsPerTrial, seed, shrinkOnFailure, maxShrinkIterations);
    }

    public PropertyOptions withSeed(long seed) {
        return new PropertyOptions(trials, maxStepsPerTrial, seed, shrinkOnFailure, maxShrinkIterations);
    }

    public PropertyOptions withShrinkOnFailure(boolean shrinkOnFailure) {
        return new PropertyOptions(trials, maxStepsPerTrial, seed, shrinkOnFailure, maxShrinkIterations);
    }

    public PropertyOptions withMaxShrinkIterations(int maxShrinkIterations) {
        return new PropertyOptions(trials, maxStepsPerTrial, seed, shrinkOnFailure, maxShrinkIterations);
    }
}
