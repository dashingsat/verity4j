package io.verifiedworkflow.core.purity.fixtures.custom_forbidden_framework;

/**
 * Pure immutable value record residing inside a custom forbidden package,
 * used to verify {@code PurityRules.forPackage(...).allowAdditionalValueTypes(...)}.
 */
public record AllowedValue(String code) {}
