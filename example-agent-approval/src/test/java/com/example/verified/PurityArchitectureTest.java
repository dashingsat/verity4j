package com.example.verified;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.verifiedworkflow.core.purity.PurityRules;
import org.junit.jupiter.api.Test;

/**
 * Architectural purity verification for the pure workflow spec package
 * (REQ-PURITY-001, REQ-PURITY-002, REQ-PURITY-003, REQ-PURITY-004, ADV-PURE-05).
 */
class PurityArchitectureTest {

    @Test
    void verifiedSpecPackageEnforcesBloodStylePurity() {
        assertThatCode(() -> PurityRules.assertVerifiedWorkflowPurity("com.example.verified.spec"))
                .doesNotThrowAnyException();
    }

    @Test
    void rejectsTemporalDependencyInsideSpecPackage() {
        assertThatThrownBy(() -> PurityRules.assertVerifiedWorkflowPurity(
                        "com.example.verified.purityfixtures.temporaldep"))
                .isInstanceOf(AssertionError.class)
                .hasMessageContaining("io.temporal");
    }
}
