package io.verity4j.temporal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;

/**
 * Phase 1 RED isolation tests for REQ-P1-003:
 * Clean {@code verity4j-temporal} runtime classpath free of {@code verity4j-core},
 * {@code com.tngtech.archunit}, and {@code io.temporal:temporal-testing}.
 */
class TemporalModuleIsolationTest {

    private static final Set<String> FORBIDDEN_TESTING_TYPE_SIMPLE_NAMES = Set.of(
            "TemporalConformanceDriver",
            "TemporalConformanceRunner",
            "ReplayOutcome",
            "TemporalPurityRules");

    @Test
    void temporalBuildGradleDeclaresOnlyAllowedProductionDependencies() throws IOException {
        Path repoRoot = findRepoRoot();
        String buildGradle = stripComments(Files.readString(repoRoot.resolve("verity4j-temporal/build.gradle")));

        assertThat(buildGradle)
                .as("verity4j-temporal must expose verity4j-api via api project(':verity4j-api')")
                .containsPattern("(?m)^\\s*api\\s+project\\s*\\(\\s*['\"]:verity4j-api['\"]\\s*\\)");

        assertThat(buildGradle)
                .as("verity4j-temporal must expose io.temporal:temporal-sdk via api")
                .containsPattern("(?m)^\\s*api\\s+['\"]io\\.temporal:temporal-sdk:[^'\"]+['\"]");

        assertThat(buildGradle)
                .as("verity4j-temporal must expose com.fasterxml.jackson.core:jackson-databind via api")
                .containsPattern("(?m)^\\s*api\\s+['\"]com\\.fasterxml\\.jackson\\.core:jackson-databind:[^'\"]+['\"]");

        assertThat(buildGradle)
                .as("verity4j-temporal/build.gradle must not depend on verity4j-core")
                .doesNotContain("verity4j-core");

        assertThat(buildGradle)
                .as("verity4j-temporal/build.gradle must not depend on ArchUnit")
                .doesNotContain("com.tngtech.archunit");

        assertThat(buildGradle)
                .as("verity4j-temporal/build.gradle must not depend on io.temporal:temporal-testing")
                .doesNotContain("temporal-testing");
    }

    @Test
    void temporalRuntimeClasspathHasNoCoreArchUnitOrTemporalTesting() {
        List<String> classpathEntries =
                Arrays.asList(System.getProperty("java.class.path", "").split(java.io.File.pathSeparator));

        List<String> violations = findForbiddenClasspathEntries(classpathEntries);
        assertThat(violations)
                .as("verity4j-temporal classpath must not include verity4j-core, archunit, or temporal-testing")
                .isEmpty();
    }

    @Test
    void antiVacuousControl_classpathScannerRejectsForbiddenTemporalDependencies() {
        List<String> poisonedClasspath = List.of(
                "/workspace/temporal-verified-java/verity4j-temporal/build/classes/java/main",
                "/workspace/temporal-verified-java/verity4j-api/build/classes/java/main",
                "/workspace/temporal-verified-java/verity4j-core/build/classes/java/main",
                "/caches/temporal-sdk-1.27.0.jar",
                "/caches/temporal-testing-1.27.0.jar",
                "/caches/archunit-1.3.0.jar",
                "/caches/verity4j-core-0.9.0-SNAPSHOT.jar");

        List<String> detected = findForbiddenClasspathEntries(poisonedClasspath);
        assertThat(detected)
                .as("Scanner must detect core, archunit, and temporal-testing while ignoring temporal-sdk and workspace name")
                .containsExactlyInAnyOrder(
                        "/workspace/temporal-verified-java/verity4j-core/build/classes/java/main",
                        "/caches/temporal-testing-1.27.0.jar",
                        "/caches/archunit-1.3.0.jar",
                        "/caches/verity4j-core-0.9.0-SNAPSHOT.jar");
    }

    @Test
    void forbiddenTestingCoreAndArchUnitClassesAreNotLoadableOnTemporalClasspath() {
        assertThatThrownBy(() -> Class.forName("io.temporal.testing.TestWorkflowEnvironment"))
                .as("io.temporal.testing.TestWorkflowEnvironment must not be loadable on verity4j-temporal classpath")
                .isInstanceOf(ClassNotFoundException.class);

        assertThatThrownBy(() -> Class.forName("com.tngtech.archunit.core.domain.JavaClasses"))
                .as("com.tngtech.archunit.core.domain.JavaClasses must not be loadable on verity4j-temporal classpath")
                .isInstanceOf(ClassNotFoundException.class);

        assertThatThrownBy(() -> Class.forName("io.verity4j.core.engine.JavaModelChecker"))
                .as("verity4j-core engine classes must not be loadable on verity4j-temporal classpath")
                .isInstanceOf(ClassNotFoundException.class);

        assertThatThrownBy(() -> Class.forName("io.verity4j.core.purity.PurityRules"))
                .as("verity4j-core purity classes must not be loadable on verity4j-temporal classpath")
                .isInstanceOf(ClassNotFoundException.class);
    }

    @Test
    void temporalMainClassesContainOnlyRuntimeTypesAndNoConformanceOrPurityTypes() throws IOException {
        Path repoRoot = findRepoRoot();
        Path temporalMainClasses = repoRoot.resolve("verity4j-temporal/build/classes/java/main");
        assertThat(temporalMainClasses).isDirectory();

        Set<String> packages = new TreeSet<>();
        Set<String> topLevelBinaryNames = new TreeSet<>();
        Set<String> simpleNames = new TreeSet<>();

        try (Stream<Path> walk = Files.walk(temporalMainClasses)) {
            walk.filter(p -> Files.isRegularFile(p) && p.toString().endsWith(".class"))
                    .forEach(p -> {
                        String rel = temporalMainClasses.relativize(p).toString().replace('\\', '/');
                        if (rel.equals("module-info.class")) {
                            return;
                        }
                        String binaryName = rel.substring(0, rel.length() - ".class".length()).replace('/', '.');
                        int lastDot = binaryName.lastIndexOf('.');
                        if (lastDot > 0) {
                            packages.add(binaryName.substring(0, lastDot));
                        }
                        if (!binaryName.contains("$")) {
                            topLevelBinaryNames.add(binaryName);
                            simpleNames.add(lastDot > 0 ? binaryName.substring(lastDot + 1) : binaryName);
                        }
                    });
        }

        assertThat(packages)
                .as("verity4j-temporal must own strictly package io.verity4j.temporal")
                .containsExactly("io.verity4j.temporal");

        assertThat(topLevelBinaryNames)
                .as("verity4j-temporal must retain TemporalEffectRunner and ObservedTransition")
                .contains(
                        "io.verity4j.temporal.TemporalEffectRunner",
                        "io.verity4j.temporal.ObservedTransition");

        assertThat(simpleNames)
                .as("verity4j-temporal must not contain types moved to verity4j-temporal-testing")
                .doesNotContainAnyElementsOf(FORBIDDEN_TESTING_TYPE_SIMPLE_NAMES);
    }

    // -------------------------------------------------------------------------
    // Helpers
    // -------------------------------------------------------------------------

    static List<String> findForbiddenClasspathEntries(List<String> entries) {
        List<String> violations = new ArrayList<>();
        for (String entry : entries) {
            if (entry == null || entry.isBlank()) {
                continue;
            }
            Path path = Path.of(entry);
            String fileName = path.getFileName() != null ? path.getFileName().toString().toLowerCase() : "";
            String normalized = entry.replace('\\', '/').toLowerCase();

            boolean isForbiddenJar = fileName.endsWith(".jar")
                    && (fileName.startsWith("archunit")
                            || fileName.startsWith("temporal-testing")
                            || fileName.startsWith("verity4j-core")
                            || fileName.startsWith("verity4j-temporal-testing"));

            boolean isForbiddenProjectDir = !fileName.endsWith(".jar")
                    && (normalized.contains("/verity4j-core/")
                            || normalized.contains("/verity4j-temporal-testing/"));

            if (isForbiddenJar || isForbiddenProjectDir) {
                violations.add(entry);
            }
        }
        return violations;
    }

    private static String stripComments(String text) {
        String withoutBlock = text.replaceAll("(?s)/\\*.*?\\*/", "");
        return withoutBlock.replaceAll("(?m)//.*$", "");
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
