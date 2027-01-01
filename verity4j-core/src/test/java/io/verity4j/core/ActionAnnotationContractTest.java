package io.verity4j.core;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.verity4j.core.annotation.Action;
import io.verity4j.core.annotation.Fairness;
import java.io.IOException;
import java.lang.reflect.Method;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;

/**
 * Phase 1 RED contract tests for REQ-P1-005: Single canonical fairness API on {@link Action}.
 */
class ActionAnnotationContractTest {

    // Matches @Action(...) annotations where a `fair = ...` attribute is used (excluding fairness/fairGroup)
    private static final Pattern ACTION_FAIR_ATTRIBUTE_PATTERN =
            Pattern.compile("@Action\\s*\\([^)]*(?<![A-Za-z0-9_])fair\\s*=", Pattern.DOTALL);

    @Test
    void actionAnnotationExposesCanonicalFairnessAndFairGroupAndRemovesFair() throws NoSuchMethodException {
        Method fairnessMethod = Action.class.getDeclaredMethod("fairness");
        assertThat(fairnessMethod.getReturnType()).isEqualTo(Fairness.class);
        assertThat(fairnessMethod.getDefaultValue()).isEqualTo(Fairness.NONE);

        Method fairGroupMethod = Action.class.getDeclaredMethod("fairGroup");
        assertThat(fairGroupMethod.getReturnType()).isEqualTo(String.class);
        assertThat(fairGroupMethod.getDefaultValue()).isEqualTo("");

        assertThatThrownBy(() -> Action.class.getDeclaredMethod("fair"))
                .as("@Action must not declare the legacy boolean fair() attribute")
                .isInstanceOf(NoSuchMethodException.class);

        List<String> attributeNames = Arrays.stream(Action.class.getDeclaredMethods())
                .map(Method::getName)
                .toList();
        assertThat(attributeNames)
                .contains("fairness", "fairGroup")
                .doesNotContain("fair");

        assertThat(Fairness.values())
                .containsExactly(Fairness.NONE, Fairness.WEAK, Fairness.STRONG);
    }

    @Test
    void repositoryJavaSourcesContainZeroLegacyActionFairAttributeUsages() throws IOException {
        Path repoRoot = findRepoRoot();
        List<String> offendingFiles = new ArrayList<>();
        int scannedJavaFiles = 0;

        try (Stream<Path> walk = Files.walk(repoRoot)) {
            List<Path> javaFiles = walk
                    .filter(Files::isRegularFile)
                    .filter(p -> p.toString().endsWith(".java"))
                    .filter(p -> !isIgnoredPath(repoRoot.relativize(p)))
                    .filter(p -> !p.getFileName().toString().equals("ActionAnnotationContractTest.java"))
                    .toList();

            for (Path javaFile : javaFiles) {
                scannedJavaFiles++;
                String source = Files.readString(javaFile);
                List<String> matches = findLegacyActionFairUsages(source);
                if (!matches.isEmpty()) {
                    offendingFiles.add(repoRoot.relativize(javaFile) + " -> " + matches);
                }
            }
        }

        assertThat(scannedJavaFiles)
                .as("Repository scanner must inspect Java source files across modules")
                .isGreaterThan(10);

        assertThat(offendingFiles)
                .as("No Java source file in the repository may use legacy @Action(... fair = ...)")
                .isEmpty();
    }

    @Test
    void antiVacuousControl_legacyFairScannerCatchesLegacyUsageAndAllowsCanonicalFairness() {
        String legacySingleLine = """
                class Spec {
                    @Action(fair = true)
                    void a() {}
                }
                """;
        String legacyWithOtherArgs = """
                class Spec {
                    @Action(name = "step", fair = false, fairGroup = "g")
                    void b() {}
                }
                """;
        String legacyMultiLine = """
                class Spec {
                    @Action(
                        name = "step",
                        fair = true
                    )
                    void c() {}
                }
                """;
        String canonicalValid = """
                class Spec {
                    // Comment mentioning @Action(fair = true) must not cause false positives
                    @Action(fairness = Fairness.WEAK, fairGroup = "execute")
                    void valid1() {}

                    @Action(fairness = Fairness.STRONG)
                    void valid2() {}

                    @Action(name = "fairness")
                    void valid3() {}
                }
                """;

        assertThat(findLegacyActionFairUsages(legacySingleLine)).hasSize(1);
        assertThat(findLegacyActionFairUsages(legacyWithOtherArgs)).hasSize(1);
        assertThat(findLegacyActionFairUsages(legacyMultiLine)).hasSize(1);
        assertThat(findLegacyActionFairUsages(canonicalValid)).isEmpty();
    }

    // -------------------------------------------------------------------------
    // Helpers
    // -------------------------------------------------------------------------

    static List<String> findLegacyActionFairUsages(String javaSource) {
        String withoutComments = stripComments(javaSource);
        List<String> matches = new ArrayList<>();
        Matcher matcher = ACTION_FAIR_ATTRIBUTE_PATTERN.matcher(withoutComments);
        while (matcher.find()) {
            matches.add(matcher.group().replaceAll("\\s+", " ").trim());
        }
        return matches;
    }

    private static boolean isIgnoredPath(Path relativePath) {
        for (Path part : relativePath) {
            String name = part.toString();
            if (name.equals(".git") || name.equals(".gradle") || name.equals("build")) {
                return true;
            }
        }
        return false;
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
