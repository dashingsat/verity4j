package io.verity4j.temporal.testing;

import io.verity4j.core.purity.PurityRules;

/**
 * Temporal-specific ArchUnit purity preset forbidding {@code io.temporal..} dependencies
 * inside pure {@code @VerifiedWorkflow} specification packages.
 */
public final class TemporalPurityRules {

    private static final String TEMPORAL_PACKAGE_PATTERN = "io.temporal..";

    private TemporalPurityRules() {}

    public static PurityRules.PurityRuleBuilder forPackage(String specPackage) {
        if (specPackage == null || specPackage.isBlank()) {
            throw new IllegalArgumentException("specPackage must not be null or blank");
        }
        return PurityRules.forPackage(specPackage).forbidPackages(TEMPORAL_PACKAGE_PATTERN);
    }

    public static void assertTemporalSpecPurity(String specPackage) {
        forPackage(specPackage).check();
    }
}
