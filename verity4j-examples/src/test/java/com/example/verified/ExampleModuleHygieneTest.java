package com.example.verified;

import static com.tngtech.archunit.core.domain.JavaClass.Predicates.resideInAnyPackage;
import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noClasses;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.tngtech.archunit.core.domain.JavaClasses;
import com.tngtech.archunit.core.importer.ClassFileImporter;
import com.tngtech.archunit.lang.ArchRule;
import io.temporal.testing.TestWorkflowEnvironment;
import io.verity4j.core.engine.JavaModelChecker;
import io.verity4j.temporal.testing.TemporalConformanceRunner;
import java.io.IOException;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;

/**
 * Phase 5 RED verification tests for REQ-P5-001 (Example Module Clean Separation).
 *
 * <p>Verifies that verification-only composition and test-driver classes live strictly under
 * {@code verity4j-examples/src/test/java}, that production packages in
 * {@code verity4j-examples/src/main/java} have zero dependencies on verification or testing
 * engines, and that {@code DemoApp} remains runnable with explicitly commented demo-harness
 * dependencies in {@code verity4j-examples/build.gradle}.
 */
class ExampleModuleHygieneTest {

    private static final List<String> VERIFICATION_ONLY_FILES = List.of(
            "AgentActionSystemSpec.java",
            "WorldState.java",
            "ExternalState.java",
            "AgentActionConformanceDriver.java");

    private static final List<String> PRODUCTION_REQUIRED_FILES = List.of(
            "AgentActionSpec.java",
            "ApprovalState.java",
            "ApprovalEffect.java",
            "FairLockSpec.java",
            "LedgerRefundSpec.java",
            "AgentActionWorkflowImpl.java",
            "DemoApp.java");

    private static final List<String> PRODUCTION_PACKAGES = List.of(
            "com.example.verified.spec",
            "com.example.verified.lock",
            "com.example.verified.ledger",
            "com.example.verified.temporal");

    private static final String[] FORBIDDEN_DEPENDENCY_PACKAGES = {
        "io.verity4j.core.engine..",
        "io.verity4j.core.property..",
        "io.verity4j.core.purity..",
        "io.verity4j.core.internal..",
        "io.verity4j.temporal.testing..",
        "io.temporal.testing..",
        "com.tngtech.archunit.."
    };

    @Test
    void verificationOnlyClassesLiveOnlyInTestSources() throws IOException {
        Path repoRoot = findRepoRoot();
        Path mainJava = repoRoot.resolve("verity4j-examples/src/main/java");
        Path testJava = repoRoot.resolve("verity4j-examples/src/test/java");

        assertThat(mainJava).isDirectory();
        assertThat(testJava).isDirectory();

        for (String fileName : VERIFICATION_ONLY_FILES) {
            List<Path> inMain = findByFileName(mainJava, fileName);
            List<Path> inTest = findByFileName(testJava, fileName);

            assertThat(inMain)
                    .as("REQ-P5-001: Verification-only class %s must NOT exist under verity4j-examples/src/main/java",
                            fileName)
                    .isEmpty();
            assertThat(inTest)
                    .as("REQ-P5-001: Verification-only class %s must exist under verity4j-examples/src/test/java",
                            fileName)
                    .isNotEmpty();
        }

        for (String prodFile : PRODUCTION_REQUIRED_FILES) {
            List<Path> inMain = findByFileName(mainJava, prodFile);
            assertThat(inMain)
                    .as("Production class %s must remain under verity4j-examples/src/main/java", prodFile)
                    .isNotEmpty();
        }
    }

    @Test
    void productionPackagesHaveZeroVerificationOrTestingDependencies() {
        Path repoRoot = findRepoRoot();
        Path mainClassesDir = repoRoot.resolve("verity4j-examples/build/classes/java/main");
        assertThat(mainClassesDir).isDirectory();

        JavaClasses productionClasses = new ClassFileImporter().importPath(mainClassesDir);
        assertThat(productionClasses)
                .as("Anti-vacuous check: imported production classes from verity4j-examples/build/classes/java/main must be non-empty")
                .isNotEmpty();

        for (String pkg : PRODUCTION_PACKAGES) {
            long countInPkg = productionClasses.stream()
                    .filter(jc -> jc.getPackageName().equals(pkg) || jc.getPackageName().startsWith(pkg + "."))
                    .count();
            assertThat(countInPkg)
                    .as("Anti-vacuous check: production package '%s' must contain at least one compiled class", pkg)
                    .isGreaterThan(0);
        }

        ArchRule noVerificationOrTestingDeps = noClasses()
                .that().resideInAnyPackage(
                        "com.example.verified.spec..",
                        "com.example.verified.lock..",
                        "com.example.verified.ledger..",
                        "com.example.verified.temporal..")
                .should().dependOnClassesThat(resideInAnyPackage(FORBIDDEN_DEPENDENCY_PACKAGES))
                .because("REQ-P5-001: Production packages in verity4j-examples/src/main/java must have zero "
                        + "dependencies on verity4j-core engines, verity4j-temporal-testing, "
                        + "io.temporal.testing, or ArchUnit");

        noVerificationOrTestingDeps.check(productionClasses);
    }

    @Test
    void antiVacuousControl_archUnitRuleCatchesForbiddenVerificationDependencies() {
        ArchRule forbiddenRule = noClasses()
                .should().dependOnClassesThat(resideInAnyPackage(FORBIDDEN_DEPENDENCY_PACKAGES));

        JavaClasses coreEngineFixture = new ClassFileImporter().importClasses(ForbiddenCoreEngineFixture.class);
        assertThatThrownBy(() -> forbiddenRule.check(coreEngineFixture))
                .as("Anti-vacuous control: ArchUnit rule must reject io.verity4j.core.engine dependency")
                .isInstanceOf(AssertionError.class)
                .hasMessageContaining("io.verity4j.core.engine");

        JavaClasses temporalTestingFixture =
                new ClassFileImporter().importClasses(ForbiddenTemporalTestingFixture.class);
        assertThatThrownBy(() -> forbiddenRule.check(temporalTestingFixture))
                .as("Anti-vacuous control: ArchUnit rule must reject io.verity4j.temporal.testing and io.temporal.testing dependencies")
                .isInstanceOf(AssertionError.class)
                .hasMessageContaining("testing");
    }

    @Test
    void demoAppRemainsRunnableWithExplicitlyCommentedHarnessDependencies() throws Exception {
        Path repoRoot = findRepoRoot();
        Path demoAppSource = repoRoot.resolve(
                "verity4j-examples/src/main/java/com/example/verified/app/DemoApp.java");
        assertThat(demoAppSource)
                .as("REQ-P5-001: DemoApp.java must remain in verity4j-examples/src/main/java")
                .isRegularFile();

        Class<?> demoAppClass = Class.forName("com.example.verified.app.DemoApp");
        Method mainMethod = demoAppClass.getMethod("main", String[].class);
        assertThat(Modifier.isPublic(mainMethod.getModifiers())).isTrue();
        assertThat(Modifier.isStatic(mainMethod.getModifiers())).isTrue();
        assertThat(mainMethod.getReturnType()).isEqualTo(void.class);

        String examplesBuildGradle = Files.readString(repoRoot.resolve("verity4j-examples/build.gradle"));
        assertThat(examplesBuildGradle)
                .as("verity4j-examples/build.gradle must keep DemoApp configured as application mainClass")
                .contains("com.example.verified.app.DemoApp");

        String comments = extractGradleComments(examplesBuildGradle);
        assertThat(comments)
                .as("REQ-P5-001: verity4j-examples/build.gradle must explicitly comment DemoApp's demo-harness dependencies")
                .isNotBlank()
                .contains("DemoApp");
        assertThat(comments)
                .as("REQ-P5-001: verity4j-examples/build.gradle comments must explain why DemoApp requires "
                        + "demo-harness dependencies (e.g., TestWorkflowEnvironment, JavaModelChecker, "
                        + "verity4j-core, or verity4j-temporal-testing)")
                .containsPattern("(?i)(TestWorkflowEnvironment|JavaModelChecker|verity4j-core|verity4j-temporal-testing|demo[- ]harness)");
    }

    // -------------------------------------------------------------------------
    // Anti-vacuous control fixtures
    // -------------------------------------------------------------------------

    @SuppressWarnings("unused")
    private static final class ForbiddenCoreEngineFixture {
        String ref() {
            return JavaModelChecker.class.getName();
        }
    }

    @SuppressWarnings("unused")
    private static final class ForbiddenTemporalTestingFixture {
        String ref() {
            return TemporalConformanceRunner.class.getName() + ":" + TestWorkflowEnvironment.class.getName();
        }
    }

    // -------------------------------------------------------------------------
    // Helpers
    // -------------------------------------------------------------------------

    private static List<Path> findByFileName(Path root, String fileName) throws IOException {
        try (Stream<Path> walk = Files.walk(root)) {
            return walk.filter(p -> Files.isRegularFile(p) && p.getFileName().toString().equals(fileName))
                    .toList();
        }
    }

    private static String extractGradleComments(String content) {
        List<String> extracted = new ArrayList<>();
        Matcher blockMatcher = Pattern.compile("(?s)/\\*.*?\\*/").matcher(content);
        while (blockMatcher.find()) {
            extracted.add(blockMatcher.group());
        }
        String withoutBlocks = blockMatcher.replaceAll("");
        Matcher lineMatcher = Pattern.compile("(?m)//.*$").matcher(withoutBlocks);
        while (lineMatcher.find()) {
            extracted.add(lineMatcher.group());
        }
        return String.join("\n", extracted);
    }

    private static Path findRepoRoot() {
        Path current = Path.of(System.getProperty("user.dir")).toAbsolutePath().normalize();
        while (current != null) {
            if (Files.isRegularFile(current.resolve("settings.gradle"))) {
                return current;
            }
            current = current.getParent();
        }
        throw new IllegalStateException("Could not locate repository root containing settings.gradle");
    }
}
