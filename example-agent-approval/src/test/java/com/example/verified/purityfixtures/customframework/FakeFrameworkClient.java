package com.example.verified.purityfixtures.customframework;

/**
 * Isolated test fixture representing an external framework class (e.g., Spring/Kafka/Restate)
 * forbidden by custom {@code PurityRules.forPackage(...).forbidPackages(...)} rules (M14).
 */
public final class FakeFrameworkClient {

    public String frameworkTag() {
        return "external-framework-v2";
    }
}
