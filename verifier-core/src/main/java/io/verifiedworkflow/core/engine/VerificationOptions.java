package io.verifiedworkflow.core.engine;

public record VerificationOptions(
        int maxStates,
        boolean checkIdempotence,
        boolean checkLiveness,
        boolean symmetryReduction,
        boolean checkDeadEffects,
        int workers) {

    public VerificationOptions {
        if (workers <= 0) {
            throw new IllegalArgumentException("options.workers() must be >= 1, got: " + workers);
        }
    }

    /** Convenience 3-arg constructor (serial BFS, symmetry reduction and dead-effect auditing disabled). */
    public VerificationOptions(int maxStates, boolean checkIdempotence, boolean checkLiveness) {
        this(maxStates, checkIdempotence, checkLiveness, false, false, 1);
    }

    public static VerificationOptions defaults() {
        return new VerificationOptions(100_000, true, true, false, false, 1);
    }

    public VerificationOptions withMaxStates(int maxStates) {
        return new VerificationOptions(
                maxStates, checkIdempotence, checkLiveness, symmetryReduction, checkDeadEffects, workers);
    }

    public VerificationOptions withCheckIdempotence(boolean checkIdempotence) {
        return new VerificationOptions(
                maxStates, checkIdempotence, checkLiveness, symmetryReduction, checkDeadEffects, workers);
    }

    public VerificationOptions withCheckLiveness(boolean checkLiveness) {
        return new VerificationOptions(
                maxStates, checkIdempotence, checkLiveness, symmetryReduction, checkDeadEffects, workers);
    }

    public VerificationOptions withSymmetryReduction(boolean symmetryReduction) {
        return new VerificationOptions(
                maxStates, checkIdempotence, checkLiveness, symmetryReduction, checkDeadEffects, workers);
    }

    public VerificationOptions withCheckDeadEffects(boolean checkDeadEffects) {
        return new VerificationOptions(
                maxStates, checkIdempotence, checkLiveness, symmetryReduction, checkDeadEffects, workers);
    }

    public VerificationOptions withWorkers(int workers) {
        return new VerificationOptions(
                maxStates, checkIdempotence, checkLiveness, symmetryReduction, checkDeadEffects, workers);
    }
}
