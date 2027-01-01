package io.verity4j.core;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.jar.JarEntry;
import java.util.jar.JarFile;
import java.util.jar.Manifest;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;

/**
 * Phase 1 RED verification tests for REQ-P1-006:
 * Gradle wrapper, Apache 2.0 LICENSE, version {@code 0.9.0-SNAPSHOT}, CI workflow,
 * {@code Automatic-Module-Name} manifests, {@code sourcesJar}/{@code javadocJar}, and
 * {@code maven-publish} scope excluding {@code verity4j-examples}.
 */
class OssPlumbingVerificationTest {

    private static final String EXPECTED_VERSION = "0.9.0-SNAPSHOT";

    private static final Map<String, String> PUBLISHED_LIBRARY_MODULES = new LinkedHashMap<>();

    static {
        PUBLISHED_LIBRARY_MODULES.put("verity4j-api", "io.verity4j.api");
        PUBLISHED_LIBRARY_MODULES.put("verity4j-core", "io.verity4j.core");
        PUBLISHED_LIBRARY_MODULES.put("verity4j-temporal", "io.verity4j.temporal");
        PUBLISHED_LIBRARY_MODULES.put("verity4j-temporal-testing", "io.verity4j.temporal.testing");
    }

    @Test
    void gradleWrapperFilesExistAndAreValid() throws IOException {
        Path repoRoot = findRepoRoot();

        Path gradlew = repoRoot.resolve("gradlew");
        assertThat(gradlew)
                .as("Root gradlew script must exist")
                .isRegularFile();
        assertThat(Files.isExecutable(gradlew))
                .as("Root gradlew script must be executable")
                .isTrue();

        Path gradlewBat = repoRoot.resolve("gradlew.bat");
        assertThat(gradlewBat)
                .as("Root gradlew.bat script must exist")
                .isRegularFile();
        assertThat(Files.size(gradlewBat)).isGreaterThan(0);

        Path wrapperProps = repoRoot.resolve("gradle/wrapper/gradle-wrapper.properties");
        assertThat(wrapperProps)
                .as("gradle/wrapper/gradle-wrapper.properties must exist")
                .isRegularFile();
        String propsContent = Files.readString(wrapperProps);
        assertThat(propsContent)
                .as("gradle-wrapper.properties must configure distributionUrl")
                .contains("distributionUrl=");

        Path wrapperJar = repoRoot.resolve("gradle/wrapper/gradle-wrapper.jar");
        assertThat(wrapperJar)
                .as("gradle/wrapper/gradle-wrapper.jar must exist")
                .isRegularFile();
        try (JarFile jar = new JarFile(wrapperJar.toFile())) {
            assertThat(jar.stream().count())
                    .as("gradle-wrapper.jar must be a valid non-empty JAR archive")
                    .isGreaterThan(0);
        }
    }

    @Test
    void rootLicenseFileIsApache20() throws IOException {
        Path license = findRepoRoot().resolve("LICENSE");
        assertThat(license)
                .as("Root LICENSE file must exist")
                .isRegularFile();

        String content = Files.readString(license);
        assertThat(content)
                .as("LICENSE must be Apache License Version 2.0")
                .contains("Apache License")
                .contains("Version 2.0");
    }

    @Test
    void ciWorkflowRunsGradlewCheckOnJdk21WithoutLocalMachinePaths() throws IOException {
        Path ciYml = findRepoRoot().resolve(".github/workflows/ci.yml");
        assertThat(ciYml)
                .as(".github/workflows/ci.yml must exist")
                .isRegularFile();

        String content = Files.readString(ciYml);
        List<String> violations = validateCiWorkflow(content);
        assertThat(violations)
                .as(".github/workflows/ci.yml must satisfy CI contract")
                .isEmpty();
    }

    @Test
    void antiVacuousControl_ciWorkflowValidatorDetectsMissingChecksAndLocalPaths() {
        String hardcodedLocalPath = """
                name: CI
                on: [push]
                jobs:
                  build:
                    runs-on: ubuntu-latest
                    steps:
                      - uses: actions/setup-java@v4
                        with:
                          java-version: '21'
                      - run: JAVA_HOME=/opt/homebrew/opt/openjdk ./gradlew check
                """;
        assertThat(validateCiWorkflow(hardcodedLocalPath))
                .anyMatch(msg -> msg.contains("/opt/homebrew/"));

        String hardcodedUsersPath = """
                name: CI
                on: [push]
                jobs:
                  build:
                    runs-on: ubuntu-latest
                    steps:
                      - uses: actions/setup-java@v4
                        with:
                          java-version: '21'
                      - run: /Users/dev/gradle check && ./gradlew check
                """;
        assertThat(validateCiWorkflow(hardcodedUsersPath))
                .anyMatch(msg -> msg.contains("/Users/"));

        String missingGradlewCheck = """
                name: CI
                on: [push]
                jobs:
                  build:
                    runs-on: ubuntu-latest
                    steps:
                      - uses: actions/setup-java@v4
                        with:
                          java-version: '21'
                      - run: ./gradlew compileJava
                """;
        assertThat(validateCiWorkflow(missingGradlewCheck))
                .anyMatch(msg -> msg.contains("./gradlew") && msg.contains("check"));

        String wrongJdkVersion = """
                name: CI
                on: [push]
                jobs:
                  build:
                    runs-on: ubuntu-latest
                    steps:
                      - uses: actions/setup-java@v4
                        with:
                          java-version: '17'
                      - run: ./gradlew check
                """;
        assertThat(validateCiWorkflow(wrongJdkVersion))
                .anyMatch(msg -> msg.contains("21"));
    }

    @Test
    void rootBuildDeclaresVersion090Snapshot() throws IOException {
        String rootBuild = stripComments(Files.readString(findRepoRoot().resolve("build.gradle")));
        assertThat(rootBuild)
                .as("Root build.gradle must set version = '0.9.0-SNAPSHOT'")
                .containsPattern("(?m)^\\s*version\\s*=\\s*['\"]0\\.9\\.0-SNAPSHOT['\"]");
    }

    @Test
    void publishedLibraryModulesProduceMainSourcesAndJavadocJarsWithAutomaticModuleNames() throws IOException {
        Path repoRoot = findRepoRoot();

        for (Map.Entry<String, String> entry : PUBLISHED_LIBRARY_MODULES.entrySet()) {
            String module = entry.getKey();
            String expectedModuleName = entry.getValue();
            Path libsDir = repoRoot.resolve(module).resolve("build/libs");

            // 1. Main JAR + Automatic-Module-Name manifest entry
            Path mainJar = libsDir.resolve(module + "-" + EXPECTED_VERSION + ".jar");
            assertThat(mainJar)
                    .as("Main JAR must exist for %s (ensure jar task builds %s)", module, mainJar)
                    .isRegularFile();

            try (JarFile jar = new JarFile(mainJar.toFile())) {
                Manifest manifest = jar.getManifest();
                assertThat(manifest)
                        .as("Main JAR for %s must have a MANIFEST.MF", module)
                        .isNotNull();
                String actualModuleName = manifest.getMainAttributes().getValue("Automatic-Module-Name");
                assertThat(actualModuleName)
                        .as("Automatic-Module-Name manifest header for %s", module)
                        .isEqualTo(expectedModuleName);

                long classCount = jar.stream()
                        .map(JarEntry::getName)
                        .filter(name -> name.endsWith(".class") && !name.equals("module-info.class"))
                        .count();
                assertThat(classCount)
                        .as("Main JAR for %s must contain compiled .class files", module)
                        .isGreaterThan(0);
            }

            // 2. Sources JAR
            Path sourcesJar = libsDir.resolve(module + "-" + EXPECTED_VERSION + "-sources.jar");
            assertThat(sourcesJar)
                    .as("Sources JAR must exist for %s (ensure sourcesJar task runs)", module)
                    .isRegularFile();
            try (JarFile jar = new JarFile(sourcesJar.toFile())) {
                long javaCount = jar.stream()
                        .map(JarEntry::getName)
                        .filter(name -> name.endsWith(".java"))
                        .count();
                assertThat(javaCount)
                        .as("Sources JAR for %s must contain .java source entries", module)
                        .isGreaterThan(0);
            }

            // 3. Javadoc JAR
            Path javadocJar = libsDir.resolve(module + "-" + EXPECTED_VERSION + "-javadoc.jar");
            assertThat(javadocJar)
                    .as("Javadoc JAR must exist for %s (ensure javadocJar task runs)", module)
                    .isRegularFile();
            try (JarFile jar = new JarFile(javadocJar.toFile())) {
                long htmlCount = jar.stream()
                        .map(JarEntry::getName)
                        .filter(name -> name.endsWith(".html"))
                        .count();
                assertThat(htmlCount)
                        .as("Javadoc JAR for %s must contain generated .html documentation", module)
                        .isGreaterThan(0);
            }
        }
    }

    @Test
    void mavenPublishAppliesToPublishedLibraryModulesAndExcludesExamples() throws IOException {
        Path repoRoot = findRepoRoot();
        String rootBuild = stripComments(Files.readString(repoRoot.resolve("build.gradle")));
        String examplesBuild = stripComments(Files.readString(repoRoot.resolve("verity4j-examples/build.gradle")));

        assertThat(examplesBuild)
                .as("verity4j-examples/build.gradle must not apply maven-publish")
                .doesNotContain("maven-publish");

        // maven-publish must be configured either centrally in root build.gradle (excluding verity4j-examples)
        // or in each of the 4 library module build.gradle files.
        boolean rootAppliesPublish = rootBuild.contains("maven-publish");
        if (rootAppliesPublish) {
            assertThat(rootBuild)
                    .as("Root build.gradle applying maven-publish must explicitly exclude verity4j-examples or target only published library modules")
                    .containsAnyOf("verity4j-examples", "verity4j-api");
        } else {
            for (String module : PUBLISHED_LIBRARY_MODULES.keySet()) {
                String modBuild = stripComments(Files.readString(repoRoot.resolve(module + "/build.gradle")));
                assertThat(modBuild)
                        .as("%s/build.gradle must apply maven-publish if root build.gradle does not", module)
                        .contains("maven-publish");
            }
        }

        // verity4j-examples/build/libs must not contain published sources/javadoc jars
        Path examplesLibs = repoRoot.resolve("verity4j-examples/build/libs");
        if (Files.isDirectory(examplesLibs)) {
            try (Stream<Path> files = Files.list(examplesLibs)) {
                List<String> unexpectedPublishingJars = files
                        .map(p -> p.getFileName().toString())
                        .filter(name -> name.endsWith("-sources.jar") || name.endsWith("-javadoc.jar"))
                        .toList();
                assertThat(unexpectedPublishingJars)
                        .as("verity4j-examples must be excluded from sourcesJar/javadocJar publishing artifacts")
                        .isEmpty();
            }
        }
    }

    // -------------------------------------------------------------------------
    // Helpers
    // -------------------------------------------------------------------------

    static List<String> validateCiWorkflow(String yamlContent) {
        List<String> violations = new ArrayList<>();
        if (!Pattern.compile("\\./gradlew\\b[^\\r\\n]*\\bcheck\\b").matcher(yamlContent).find()) {
            violations.add("CI workflow must invoke ./gradlew check");
        }
        if (!Pattern.compile("(?m)java-version\\s*:\\s*['\"]?21['\"]?").matcher(yamlContent).find()) {
            violations.add("CI workflow must configure JDK 21 (java-version: 21)");
        }
        if (yamlContent.contains("/Users/")) {
            violations.add("CI workflow must not contain hardcoded local path '/Users/'");
        }
        if (yamlContent.contains("/opt/homebrew/")) {
            violations.add("CI workflow must not contain hardcoded local path '/opt/homebrew/'");
        }
        if (yamlContent.contains("C:\\Users\\")) {
            violations.add("CI workflow must not contain hardcoded local path 'C:\\Users\\'");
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
