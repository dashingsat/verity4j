package io.verifiedworkflow.core;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.verifiedworkflow.core.purity.PurityRules;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * Self-tests for REQ-PURITY-001..004 and bypass vectors ADV-PURE-01..04, ADV-PURE-06.
 * Every fixture lives in its own isolated subpackage under
 * {@code io.verifiedworkflow.core.purity.fixtures.<case_name>}.
 */
class PurityRulesSelfTest {

    private static final String FIXTURES_ROOT = "io.verifiedworkflow.core.purity.fixtures.";

    // -------------------------------------------------------------------------
    // REQ-PURITY-001: Zero Temporal SDK Coupling in verifier-core
    // -------------------------------------------------------------------------

    @Test
    void verifierCoreHasZeroTemporalClassesOnClasspath() throws IOException {
        assertThatThrownBy(() -> Class.forName("io.temporal.workflow.Workflow"))
                .isInstanceOf(ClassNotFoundException.class);
        assertThatThrownBy(() -> Class.forName("io.temporal.activity.Activity"))
                .isInstanceOf(ClassNotFoundException.class);

        Path buildGradle = Path.of("build.gradle");
        if (!Files.exists(buildGradle)) {
            buildGradle = Path.of("verifier-core/build.gradle");
        }
        assertThat(buildGradle).exists();

        List<String> activeLines = Files.readAllLines(buildGradle).stream()
                .map(line -> {
                    int commentIdx = line.indexOf("//");
                    return commentIdx >= 0 ? line.substring(0, commentIdx) : line;
                })
                .toList();
        assertThat(activeLines)
                .as("verifier-core/build.gradle must declare zero io.temporal dependencies")
                .noneMatch(line -> line.contains("io.temporal"));
    }

    // -------------------------------------------------------------------------
    // REQ-PURITY-002: Static Purity Rule — Forbidden Packages (+ ADV-PURE-03/04)
    // -------------------------------------------------------------------------

    @Test
    void acceptsCleanPureSpecPackage() {
        assertThatCode(() -> PurityRules.assertVerifiedWorkflowPurity(FIXTURES_ROOT + "clean_spec"))
                .doesNotThrowAnyException();
    }

    @Test
    void rejectsAllImpurePackageBypassVectors() {
        List<String> impurePackageCases = List.of(
                "impure_java_io",
                "impure_nio_file",
                "impure_java_net",
                "impure_java_sql",
                "impure_util_random",
                "impure_secure_random",
                "impure_util_date",
                "impure_completable_future",
                "impure_helper_class");

        for (String fixtureCase : impurePackageCases) {
            String pkg = FIXTURES_ROOT + fixtureCase;
            assertThatThrownBy(() -> PurityRules.assertVerifiedWorkflowPurity(pkg))
                    .as("Expected ArchUnit AssertionError for impure fixture package: %s", pkg)
                    .isInstanceOf(AssertionError.class);
        }
    }

    // -------------------------------------------------------------------------
    // REQ-PURITY-003: Static Purity Rule — Nondeterministic Calls (+ ADV-PURE-01/02/04)
    // -------------------------------------------------------------------------

    @Test
    void acceptsPureDeterministicLogicAndValueTypes() {
        assertThatCode(() -> PurityRules.assertVerifiedWorkflowPurity(FIXTURES_ROOT + "clean_value_types"))
                .doesNotThrowAnyException();
    }

    @Test
    void rejectsAllNondeterministicCallsIncludingLambdas() {
        List<String> nondeterministicCases = List.of(
                "impure_current_time_millis",
                "impure_nano_time",
                "impure_math_random",
                "impure_uuid_random",
                "impure_instant_now",
                "impure_local_date_time_now",
                "impure_clock_system_utc",
                "impure_clock_system_default",
                "impure_system_getenv",
                "impure_thread_sleep",
                "impure_thread_local_random",
                "impure_static_init",
                "impure_lambda_method_ref",
                "impure_stream_lambda_uuid");

        for (String fixtureCase : nondeterministicCases) {
            String pkg = FIXTURES_ROOT + fixtureCase;
            assertThatThrownBy(() -> PurityRules.assertVerifiedWorkflowPurity(pkg))
                    .as("Expected ArchUnit AssertionError for nondeterministic fixture package: %s", pkg)
                    .isInstanceOf(AssertionError.class);
        }
    }

    // -------------------------------------------------------------------------
    // REQ-PURITY-004: Stateless Spec Class Rule (+ ADV-PURE-06)
    // -------------------------------------------------------------------------

    @Test
    void acceptsStatelessSpecWithStaticFinalConstants() {
        assertThatCode(() -> PurityRules.assertVerifiedWorkflowPurity(FIXTURES_ROOT + "clean_stateless_constants"))
                .doesNotThrowAnyException();
    }

    @Test
    void rejectsMutableInstanceAndStaticFields() {
        String instanceFieldPkg = FIXTURES_ROOT + "impure_mutable_instance_field";
        assertThatThrownBy(() -> PurityRules.assertVerifiedWorkflowPurity(instanceFieldPkg))
                .as("Expected ArchUnit AssertionError for mutable instance field fixture: %s", instanceFieldPkg)
                .isInstanceOf(AssertionError.class);

        String staticFieldPkg = FIXTURES_ROOT + "impure_mutable_static_field";
        assertThatThrownBy(() -> PurityRules.assertVerifiedWorkflowPurity(staticFieldPkg))
                .as("Expected ArchUnit AssertionError for mutable static field fixture: %s", staticFieldPkg)
                .isInstanceOf(AssertionError.class);
    }
}
