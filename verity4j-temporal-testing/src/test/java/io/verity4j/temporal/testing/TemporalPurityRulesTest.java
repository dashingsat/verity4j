package io.verity4j.temporal.testing;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.verity4j.core.purity.PurityRules;
import io.verity4j.temporal.testing.purityfixtures.custom_forbidden.CustomAllowedValue;
import org.junit.jupiter.api.Test;

/**
 * Independent Red-Phase tests for REQ-B1-04 (TemporalPurityRules & core decoupling).
 */
class TemporalPurityRulesTest {

    private static final String FIXTURES_ROOT = "io.verity4j.temporal.testing.purityfixtures.";
    private static final String CUSTOM_FORBIDDEN_PKG = FIXTURES_ROOT + "custom_forbidden..";

    @Test
    void temporalReferencePassesCorePurityRulesAndFailsTemporalPurityRules() {
        String temporalRefPkg = FIXTURES_ROOT + "temporal_ref";

        // Core PurityRules is framework-agnostic: io.temporal.. is NOT forbidden by default
        assertThatCode(() -> PurityRules.assertVerifiedWorkflowPurity(temporalRefPkg))
                .as("Core PurityRules must NOT forbid io.temporal.. by default (REQ-B1-04)")
                .doesNotThrowAnyException();

        // TemporalPurityRules MUST forbid io.temporal.. and mention io.temporal in the AssertionError
        assertThatThrownBy(() -> TemporalPurityRules.assertTemporalSpecPurity(temporalRefPkg))
                .as("TemporalPurityRules must reject specs referencing io.temporal.workflow.Workflow")
                .isInstanceOf(AssertionError.class)
                .hasMessageContaining("io.temporal");
    }

    @Test
    void cleanSpecPassesTemporalPurityRules() {
        String cleanPkg = FIXTURES_ROOT + "clean_temporal_spec";

        assertThatCode(() -> TemporalPurityRules.assertTemporalSpecPurity(cleanPkg))
                .doesNotThrowAnyException();
        assertThatCode(() -> TemporalPurityRules.forPackage(cleanPkg).check())
                .doesNotThrowAnyException();
    }

    @Test
    void forPackageSupportsChainingForbidPackagesAndAllowAdditionalValueTypes() {
        String whitelistedPkg = FIXTURES_ROOT + "custom_whitelisted";
        String forbiddenUsePkg = FIXTURES_ROOT + "custom_forbidden_use";
        String temporalRefPkg = FIXTURES_ROOT + "temporal_ref";

        // Whitelisted value type passes when allowed
        assertThatCode(() -> TemporalPurityRules.forPackage(whitelistedPkg)
                .forbidPackages(CUSTOM_FORBIDDEN_PKG)
                .allowAdditionalValueTypes(CustomAllowedValue.class)
                .check())
                .doesNotThrowAnyException();

        // Anti-vacuous control: without allowAdditionalValueTypes, the custom forbidden package fails
        assertThatThrownBy(() -> TemporalPurityRules.forPackage(whitelistedPkg)
                .forbidPackages(CUSTOM_FORBIDDEN_PKG)
                .check())
                .isInstanceOf(AssertionError.class);

        // Non-whitelisted class in custom forbidden package still fails
        assertThatThrownBy(() -> TemporalPurityRules.forPackage(forbiddenUsePkg)
                .forbidPackages(CUSTOM_FORBIDDEN_PKG)
                .allowAdditionalValueTypes(CustomAllowedValue.class)
                .check())
                .isInstanceOf(AssertionError.class);

        // Chaining custom forbids/whitelists must preserve io.temporal.. prohibition
        assertThatThrownBy(() -> TemporalPurityRules.forPackage(temporalRefPkg)
                .forbidPackages(CUSTOM_FORBIDDEN_PKG)
                .allowAdditionalValueTypes(CustomAllowedValue.class)
                .check())
                .isInstanceOf(AssertionError.class)
                .hasMessageContaining("io.temporal");
    }

    @Test
    void rejectsNullBlankAndEmptyPackages() {
        assertThatThrownBy(() -> TemporalPurityRules.assertTemporalSpecPurity(null))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> TemporalPurityRules.assertTemporalSpecPurity(""))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> TemporalPurityRules.assertTemporalSpecPurity("   "))
                .isInstanceOf(IllegalArgumentException.class);

        assertThatThrownBy(() -> TemporalPurityRules.forPackage(null).check())
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> TemporalPurityRules.forPackage("").check())
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> TemporalPurityRules.forPackage("   ").check())
                .isInstanceOf(IllegalArgumentException.class);

        String missingPkg = FIXTURES_ROOT + "nonexistent_temporal_empty_pkg_xyz";
        assertThatThrownBy(() -> TemporalPurityRules.assertTemporalSpecPurity(missingPkg))
                .isInstanceOf(AssertionError.class);
        assertThatThrownBy(() -> TemporalPurityRules.forPackage(missingPkg).check())
                .isInstanceOf(AssertionError.class);
    }
}
