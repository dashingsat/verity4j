package io.verity4j.temporal.testing;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.jar.JarEntry;
import java.util.jar.JarFile;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;

/**
 * Phase 1 RED contract tests for REQ-P1-004:
 * {@code verity4j-temporal-testing} module ownership under {@code io.verity4j.temporal.testing}
 * and zero JPMS split packages across all 4 published library JARs.
 */
class TemporalTestingModuleContractTest {

    private static final String EXPECTED_VERSION = "0.9.0-SNAPSHOT";

    private static final List<String> EXPECTED_TESTING_TYPES = List.of(
            "io.verity4j.temporal.testing.TemporalConformanceDriver",
            "io.verity4j.temporal.testing.TemporalConformanceRunner",
            "io.verity4j.temporal.testing.ReplayOutcome",
            "io.verity4j.temporal.testing.TemporalPurityRules");

    private static final Map<String, Set<String>> EXPECTED_MODULE_PACKAGES = new LinkedHashMap<>();

    static {
        EXPECTED_MODULE_PACKAGES.put(
                "verity4j-api",
                Set.of("io.verity4j.core.annotation", "io.verity4j.core.effect"));
        EXPECTED_MODULE_PACKAGES.put(
                "verity4j-core",
                Set.of(
                        "io.verity4j.core.engine",
                        "io.verity4j.core.property",
                        "io.verity4j.core.purity",
                        "io.verity4j.core.internal"));
        EXPECTED_MODULE_PACKAGES.put(
                "verity4j-temporal",
                Set.of("io.verity4j.temporal"));
        EXPECTED_MODULE_PACKAGES.put(
                "verity4j-temporal-testing",
                Set.of("io.verity4j.temporal.testing"));
    }

    @Test
    void temporalTestingModuleHostsAllFourConformanceAndPurityTypesInTestingPackage() throws Exception {
        Path repoRoot = findRepoRoot();
        Path testingMainClasses = repoRoot.resolve("verity4j-temporal-testing/build/classes/java/main");
        assertThat(testingMainClasses)
                .as("verity4j-temporal-testing main classes directory must exist")
                .isDirectory();

        for (String fqcn : EXPECTED_TESTING_TYPES) {
            Class<?> loaded = Class.forName(fqcn);
            assertThat(loaded.getPackageName())
                    .as("Type %s must reside in io.verity4j.temporal.testing", fqcn)
                    .isEqualTo("io.verity4j.temporal.testing");

            Path expectedClassFile = testingMainClasses.resolve(fqcn.replace('.', '/') + ".class");
            assertThat(expectedClassFile)
                    .as("Class file for %s must be owned by verity4j-temporal-testing", fqcn)
                    .isRegularFile();
        }

        // Verify verity4j-temporal-testing owns strictly io.verity4j.temporal.testing
        Set<String> ownedPackages = new TreeSet<>();
        try (Stream<Path> walk = Files.walk(testingMainClasses)) {
            walk.filter(p -> Files.isRegularFile(p) && p.toString().endsWith(".class"))
                    .forEach(p -> {
                        String rel = testingMainClasses.relativize(p).toString().replace('\\', '/');
                        if (!rel.equals("module-info.class")) {
                            int lastSlash = rel.lastIndexOf('/');
                            if (lastSlash > 0) {
                                ownedPackages.add(rel.substring(0, lastSlash).replace('/', '.'));
                            }
                        }
                    });
        }
        assertThat(ownedPackages)
                .as("verity4j-temporal-testing must own strictly io.verity4j.temporal.testing (zero split with io.verity4j.temporal)")
                .containsExactly("io.verity4j.temporal.testing");
    }

    @Test
    void temporalTestingBuildGradleDeclaresExpectedApiDependencies() throws IOException {
        Path repoRoot = findRepoRoot();
        String buildGradle = stripComments(Files.readString(repoRoot.resolve("verity4j-temporal-testing/build.gradle")));

        assertThat(buildGradle)
                .as("verity4j-temporal-testing must expose verity4j-temporal via api")
                .containsPattern("(?m)^\\s*api\\s+project\\s*\\(\\s*['\"]:verity4j-temporal['\"]\\s*\\)");

        assertThat(buildGradle)
                .as("verity4j-temporal-testing must expose verity4j-core via api")
                .containsPattern("(?m)^\\s*api\\s+project\\s*\\(\\s*['\"]:verity4j-core['\"]\\s*\\)");

        assertThat(buildGradle)
                .as("verity4j-temporal-testing must expose io.temporal:temporal-testing via api")
                .containsPattern("(?m)^\\s*api\\s+['\"]io\\.temporal:temporal-testing:[^'\"]+['\"]");
    }

    @Test
    void allFourLibraryJarsExistAreNonEmptyAndHaveZeroJpmsSplitPackages() throws IOException {
        Path repoRoot = findRepoRoot();
        Map<String, Set<String>> packagesByModule = new LinkedHashMap<>();

        for (String module : EXPECTED_MODULE_PACKAGES.keySet()) {
            Path jarPath = repoRoot.resolve(module)
                    .resolve("build/libs")
                    .resolve(module + "-" + EXPECTED_VERSION + ".jar");
            assertThat(jarPath)
                    .as("Built library JAR must exist for %s at %s", module, jarPath)
                    .isRegularFile();

            Set<String> packages = extractPackagesFromJar(jarPath);
            assertThat(packages)
                    .as("Library JAR for %s must be non-empty and contain compiled packages", module)
                    .isNotEmpty();

            assertThat(packages)
                    .as("Library JAR for %s must own exact expected packages", module)
                    .containsExactlyInAnyOrderElementsOf(EXPECTED_MODULE_PACKAGES.get(module));

            packagesByModule.put(module, packages);
        }

        Map<String, Set<String>> splitPackages = findSplitPackages(packagesByModule);
        assertThat(splitPackages)
                .as("No Java package may be split across multiple published library JARs")
                .isEmpty();
    }

    @Test
    void antiVacuousControl_splitPackageDetectorFlagsOverlappingPackages() {
        Map<String, Set<String>> overlapping = new LinkedHashMap<>();
        overlapping.put("verity4j-api", Set.of("io.verity4j.core.annotation", "io.verity4j.core.effect"));
        overlapping.put("verity4j-core", Set.of("io.verity4j.core.engine", "io.verity4j.core.effect"));
        overlapping.put("verity4j-temporal", Set.of("io.verity4j.temporal"));
        overlapping.put("verity4j-temporal-testing", Set.of("io.verity4j.temporal", "io.verity4j.temporal.testing"));

        Map<String, Set<String>> splits = findSplitPackages(overlapping);

        assertThat(splits)
                .as("Split-package detector must flag every package owned by more than one module")
                .containsKeys("io.verity4j.temporal", "io.verity4j.core.effect");
        assertThat(splits.get("io.verity4j.temporal"))
                .containsExactlyInAnyOrder("verity4j-temporal", "verity4j-temporal-testing");
        assertThat(splits.get("io.verity4j.core.effect"))
                .containsExactlyInAnyOrder("verity4j-api", "verity4j-core");
    }

    // -------------------------------------------------------------------------
    // Helpers
    // -------------------------------------------------------------------------

    static Set<String> extractPackagesFromJar(Path jarPath) throws IOException {
        Set<String> packages = new TreeSet<>();
        try (JarFile jar = new JarFile(jarPath.toFile())) {
            jar.stream()
                    .map(JarEntry::getName)
                    .filter(name -> name.endsWith(".class"))
                    .filter(name -> !name.startsWith("META-INF/"))
                    .filter(name -> !name.equals("module-info.class"))
                    .forEach(name -> {
                        int lastSlash = name.lastIndexOf('/');
                        String pkg = lastSlash > 0 ? name.substring(0, lastSlash).replace('/', '.') : "";
                        packages.add(pkg);
                    });
        }
        return packages;
    }

    static Map<String, Set<String>> findSplitPackages(Map<String, Set<String>> modulePackages) {
        Map<String, Set<String>> packageOwners = new TreeMap<>();
        for (Map.Entry<String, Set<String>> entry : modulePackages.entrySet()) {
            String module = entry.getKey();
            for (String pkg : entry.getValue()) {
                packageOwners.computeIfAbsent(pkg, ignored -> new TreeSet<>()).add(module);
            }
        }
        Map<String, Set<String>> splits = new TreeMap<>();
        for (Map.Entry<String, Set<String>> entry : packageOwners.entrySet()) {
            if (entry.getValue().size() > 1) {
                splits.put(entry.getKey(), entry.getValue());
            }
        }
        return splits;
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
