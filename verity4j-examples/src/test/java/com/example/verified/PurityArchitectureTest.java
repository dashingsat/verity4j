package com.example.verified;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.verity4j.core.purity.PurityRules;
import io.verity4j.temporal.testing.TemporalPurityRules;
import org.junit.jupiter.api.Test;

/**
 * Architectural purity verification for the pure workflow spec package
 * (REQ-PURITY-001..004, ADV-PURE-05, REQ-B1-04).
 */
class PurityArchitectureTest {

    @Test
    void verifiedSpecPackageEnforcesBloodStylePurity() {
        assertThatCode(() -> PurityRules.assertVerifiedWorkflowPurity("com.example.verified.spec"))
                .doesNotThrowAnyException();
        assertThatCode(() -> TemporalPurityRules.assertTemporalSpecPurity("com.example.verified.spec"))
                .doesNotThrowAnyException();
    }

    @Test
    void rejectsTemporalDependencyViaTemporalPurityRulesWhileCoreRemainsFrameworkAgnostic() {
        assertThatCode(() -> PurityRules.assertVerifiedWorkflowPurity(
                        "com.example.verified.purityfixtures.temporaldep"))
                .as("Core PurityRules must remain framework-agnostic and not forbid io.temporal by default")
                .doesNotThrowAnyException();

        assertThatThrownBy(() -> TemporalPurityRules.assertTemporalSpecPurity(
                        "com.example.verified.purityfixtures.temporaldep"))
                .isInstanceOf(AssertionError.class)
                .hasMessageContaining("io.temporal");
    }
}
