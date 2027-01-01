package io.verity4j.core.engine;

import io.verity4j.core.internal.StateImmutabilityValidator;
import java.util.Set;

public record VerificationOptions(
        int maxStates,
        boolean checkIdempotence,
        boolean checkLiveness,
        boolean symmetryReduction,
        boolean checkDeadEffects,
        int workers,
        Set<Class<?>> allowedValueTypes) {

    public VerificationOptions {
        if (workers <= 0) {
            throw new IllegalArgumentException("options.workers() must be >= 1, got: " + workers);
        }
        if (allowedValueTypes == null) {
            allowedValueTypes = Set.of();
        } else {
            StateImmutabilityValidator.validateAllowedValueTypes(allowedValueTypes);
            allowedValueTypes = Set.copyOf(allowedValueTypes);
        }
    }

    /** Convenience 3-arg constructor (serial BFS, symmetry reduction and dead-effect auditing disabled). */
    public VerificationOptions(int maxStates, boolean checkIdempotence, boolean checkLiveness) {
        this(maxStates, checkIdempotence, checkLiveness, false, false, 1, Set.of());
    }

    /** Backward-compatible 6-arg constructor with empty {@code allowedValueTypes}. */
    public VerificationOptions(
            int maxStates,
            boolean checkIdempotence,
            boolean checkLiveness,
            boolean symmetryReduction,
            boolean checkDeadEffects,
            int workers) {
        this(maxStates, checkIdempotence, checkLiveness, symmetryReduction, checkDeadEffects, workers, Set.of());
    }

    public static VerificationOptions defaults() {
        return new VerificationOptions(100_000, true, true, false, false, 1, Set.of());
    }

    public VerificationOptions withMaxStates(int maxStates) {
        return new VerificationOptions(
                maxStates,
                checkIdempotence,
                checkLiveness,
                symmetryReduction,
                checkDeadEffects,
                workers,
                allowedValueTypes);
    }

    public VerificationOptions withCheckIdempotence(boolean checkIdempotence) {
        return new VerificationOptions(
                maxStates,
                checkIdempotence,
                checkLiveness,
                symmetryReduction,
                checkDeadEffects,
                workers,
                allowedValueTypes);
    }

    public VerificationOptions withCheckLiveness(boolean checkLiveness) {
        return new VerificationOptions(
                maxStates,
                checkIdempotence,
                checkLiveness,
                symmetryReduction,
                checkDeadEffects,
                workers,
                allowedValueTypes);
    }

    public VerificationOptions withSymmetryReduction(boolean symmetryReduction) {
        return new VerificationOptions(
                maxStates,
                checkIdempotence,
                checkLiveness,
                symmetryReduction,
                checkDeadEffects,
                workers,
                allowedValueTypes);
    }

    public VerificationOptions withCheckDeadEffects(boolean checkDeadEffects) {
        return new VerificationOptions(
                maxStates,
                checkIdempotence,
                checkLiveness,
                symmetryReduction,
                checkDeadEffects,
                workers,
                allowedValueTypes);
    }

    public VerificationOptions withWorkers(int workers) {
        return new VerificationOptions(
                maxStates,
                checkIdempotence,
                checkLiveness,
                symmetryReduction,
                checkDeadEffects,
                workers,
                allowedValueTypes);
    }

    public VerificationOptions withAllowedValueTypes(Class<?>... types) {
        Set<Class<?>> merged = StateImmutabilityValidator.mergeAllowedValueTypes(allowedValueTypes, types);
        return new VerificationOptions(
                maxStates,
                checkIdempotence,
                checkLiveness,
                symmetryReduction,
                checkDeadEffects,
                workers,
                merged);
    }
}
