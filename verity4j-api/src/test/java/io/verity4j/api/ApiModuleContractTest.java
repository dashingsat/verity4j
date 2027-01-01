package io.verity4j.api;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.verity4j.core.effect.Effect;
import io.verity4j.core.effect.ObservedStep;
import java.io.BufferedInputStream;
import java.io.DataInputStream;
import java.io.IOException;
import java.lang.reflect.RecordComponent;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;

/**
 * Phase 1 RED contract tests for REQ-P1-001: Zero-Dependency {@code verity4j-api} module,
 * package ownership, and 5-field immutable {@link ObservedStep} record contract.
 */
class ApiModuleContractTest {

    private static final Set<String> EXPECTED_ANNOTATION_CLASSES = Set.of(
            "io.verity4j.core.annotation.Absorbing",
            "io.verity4j.core.annotation.Action",
            "io.verity4j.core.annotation.AlwaysEventually",
            "io.verity4j.core.annotation.Arbitrary",
            "io.verity4j.core.annotation.Domain",
            "io.verity4j.core.annotation.Eventually",
            "io.verity4j.core.annotation.EventuallyAlways",
            "io.verity4j.core.annotation.Fairness",
            "io.verity4j.core.annotation.Goal",
            "io.verity4j.core.annotation.InitialState",
            "io.verity4j.core.annotation.Invariant",
            "io.verity4j.core.annotation.LeadsTo",
            "io.verity4j.core.annotation.LeadsToList",
            "io.verity4j.core.annotation.Range",
            "io.verity4j.core.annotation.StatePredicate",
            "io.verity4j.core.annotation.StepInvariant",
            "io.verity4j.core.annotation.Symmetric",
            "io.verity4j.core.annotation.VerifiedWorkflow");

    private static final Set<String> EXPECTED_EFFECT_CLASSES = Set.of(
            "io.verity4j.core.effect.Effect",
            "io.verity4j.core.effect.EffectDispatcher",
            "io.verity4j.core.effect.ObservedStep",
            "io.verity4j.core.effect.Outcome",
            "io.verity4j.core.effect.StepResult");

    private static final Set<String> ALLOWED_API_PACKAGES =
            Set.of("io.verity4j.core.annotation", "io.verity4j.core.effect");

    private static final Pattern MAIN_DEPENDENCY_PATTERN = Pattern.compile(
            "(?m)^\\s*(api|implementation|compileOnly|compileOnlyApi|runtimeOnly)\\s*(?:\\(|\\s+['\"])");

    private record TestEffect(String id) implements Effect {}

    // -------------------------------------------------------------------------
    // REQ-P1-001: ObservedStep 5-field immutable record contract
    // -------------------------------------------------------------------------

    @Test
    void observedStepRecordHasExactFiveComponents() {
        assertThat(ObservedStep.class.isRecord()).isTrue();
        List<String> componentNames = Arrays.stream(ObservedStep.class.getRecordComponents())
                .map(RecordComponent::getName)
                .toList();
        assertThat(componentNames)
                .containsExactly("actionName", "args", "resultingState", "emittedEffects", "note");
    }

    @Test
    void observedStepCanonicalConstructorStoresFieldsAndDefensivelyCopiesLists() {
        List<Object> mutableArgs = new ArrayList<>(List.of("order-1", 42));
        Effect e1 = new TestEffect("charge");
        Effect e2 = new TestEffect("notify");
        List<Effect> mutableEffects = new ArrayList<>(List.of(e1));

        ObservedStep<String> step =
                new ObservedStep<>("placeOrder", mutableArgs, "SUBMITTED", mutableEffects, "initial");

        // Mutating caller lists after construction must not affect ObservedStep
        mutableArgs.add("mutated-arg");
        mutableEffects.add(e2);

        assertThat(step.actionName()).isEqualTo("placeOrder");
        assertThat(step.args()).containsExactly("order-1", 42);
        assertThat(step.resultingState()).isEqualTo("SUBMITTED");
        assertThat(step.emittedEffects()).containsExactly(e1);
        assertThat(step.note()).isEqualTo("initial");

        // Returned lists must be unmodifiable
        assertThatThrownBy(() -> step.args().add("x"))
                .isInstanceOf(UnsupportedOperationException.class);
        assertThatThrownBy(() -> step.emittedEffects().add(e2))
                .isInstanceOf(UnsupportedOperationException.class);
    }

    @Test
    void observedStepCanonicalConstructorNormalizesNullArgsEffectsAndNote() {
        ObservedStep<String> step = new ObservedStep<>("approve", null, "APPROVED", null, null);

        assertThat(step.actionName()).isEqualTo("approve");
        assertThat(step.args()).isEmpty();
        assertThat(step.resultingState()).isEqualTo("APPROVED");
        assertThat(step.emittedEffects()).isEmpty();
        assertThat(step.note()).isEmpty();
    }

    @Test
    void observedStepRejectsNullElementInsideArgsWithNullPointerException() {
        List<Object> argsWithNull = new ArrayList<>();
        argsWithNull.add("valid");
        argsWithNull.add(null);

        assertThatThrownBy(() -> new ObservedStep<>("act", argsWithNull, "S1", List.of(), "note"))
                .isInstanceOf(NullPointerException.class);
        assertThatThrownBy(() -> ObservedStep.of("act", argsWithNull, "S1", "note"))
                .isInstanceOf(NullPointerException.class);
        assertThatThrownBy(() -> ObservedStep.of("act", argsWithNull, "S1", List.of(), "note"))
                .isInstanceOf(NullPointerException.class);
    }

    @Test
    void observedStepRejectsNullElementInsideEmittedEffectsWithNullPointerException() {
        List<Effect> effectsWithNull = new ArrayList<>();
        effectsWithNull.add(new TestEffect("e1"));
        effectsWithNull.add(null);

        assertThatThrownBy(() -> new ObservedStep<>("act", List.of(), "S1", effectsWithNull, "note"))
                .isInstanceOf(NullPointerException.class);
        assertThatThrownBy(() -> ObservedStep.of("act", "S1", effectsWithNull))
                .isInstanceOf(NullPointerException.class);
        assertThatThrownBy(() -> ObservedStep.of("act", List.of(), "S1", effectsWithNull, "note"))
                .isInstanceOf(NullPointerException.class);
    }

    @Test
    void observedStepTwoArgFactoryDefaultsArgsEffectsAndNote() {
        ObservedStep<String> step = ObservedStep.of("submit", "PENDING");

        assertThat(step.actionName()).isEqualTo("submit");
        assertThat(step.args()).isEmpty();
        assertThat(step.resultingState()).isEqualTo("PENDING");
        assertThat(step.emittedEffects()).isEmpty();
        assertThat(step.note()).isEmpty();
    }

    @Test
    void observedStepThreeArgFactorySupportsEffectSubtypesDefensiveCopyAndNull() {
        TestEffect e1 = new TestEffect("e1");
        TestEffect e2 = new TestEffect("e2");
        List<TestEffect> mutableEffects = new ArrayList<>(List.of(e1));

        ObservedStep<String> step = ObservedStep.of("dispatch", "RUNNING", mutableEffects);
        mutableEffects.add(e2);

        assertThat(step.actionName()).isEqualTo("dispatch");
        assertThat(step.args()).isEmpty();
        assertThat(step.resultingState()).isEqualTo("RUNNING");
        assertThat(step.emittedEffects()).containsExactly(e1);
        assertThat(step.note()).isEmpty();

        ObservedStep<String> nullEffectsStep = ObservedStep.of("dispatch", "RUNNING", null);
        assertThat(nullEffectsStep.emittedEffects()).isEmpty();
    }

    @Test
    void observedStepFourArgFactoryDefaultsEmittedEffectsToEmptyList() {
        List<Object> mutableArgs = new ArrayList<>(List.of("k", 7));
        ObservedStep<String> step = ObservedStep.of("retry", mutableArgs, "RETRYING", "attempt-2");
        mutableArgs.add("mutated");

        assertThat(step.actionName()).isEqualTo("retry");
        assertThat(step.args()).containsExactly("k", 7);
        assertThat(step.resultingState()).isEqualTo("RETRYING");
        assertThat(step.emittedEffects()).isEmpty();
        assertThat(step.note()).isEqualTo("attempt-2");

        ObservedStep<String> nullsStep = ObservedStep.of("retry", null, "RETRYING", null);
        assertThat(nullsStep.args()).isEmpty();
        assertThat(nullsStep.emittedEffects()).isEmpty();
        assertThat(nullsStep.note()).isEmpty();
    }

    @Test
    void observedStepFiveArgFactoryPopulatesAllFieldsAndHandlesNulls() {
        TestEffect e1 = new TestEffect("e1");
        List<Object> mutableArgs = new ArrayList<>(List.of("id-9"));
        List<TestEffect> mutableEffects = new ArrayList<>(List.of(e1));

        ObservedStep<String> step =
                ObservedStep.of("complete", mutableArgs, "DONE", mutableEffects, "ok");
        mutableArgs.clear();
        mutableEffects.clear();

        assertThat(step.actionName()).isEqualTo("complete");
        assertThat(step.args()).containsExactly("id-9");
        assertThat(step.resultingState()).isEqualTo("DONE");
        assertThat(step.emittedEffects()).containsExactly(e1);
        assertThat(step.note()).isEqualTo("ok");

        ObservedStep<String> nullsStep = ObservedStep.of("complete", null, "DONE", null, null);
        assertThat(nullsStep.args()).isEmpty();
        assertThat(nullsStep.emittedEffects()).isEmpty();
        assertThat(nullsStep.note()).isEmpty();
    }

    // -------------------------------------------------------------------------
    // REQ-P1-001: Package & type ownership in verity4j-api
    // -------------------------------------------------------------------------

    @Test
    void apiModuleOwnsAllExpectedAnnotationAndEffectTypesAndZeroStrayPackages() throws IOException {
        Path repoRoot = findRepoRoot();
        Path apiMainClasses = repoRoot.resolve("verity4j-api/build/classes/java/main");
        assertThat(apiMainClasses)
                .as("verity4j-api main classes directory must exist")
                .isDirectory();

        Set<String> discoveredPackages = new TreeSet<>();
        Set<String> discoveredTopLevelClasses = new TreeSet<>();

        try (Stream<Path> walk = Files.walk(apiMainClasses)) {
            walk.filter(p -> Files.isRegularFile(p) && p.toString().endsWith(".class"))
                    .forEach(classFile -> {
                        String rel = apiMainClasses.relativize(classFile).toString().replace('\\', '/');
                        if (rel.equals("module-info.class")) {
                            return;
                        }
                        String binaryName = rel.substring(0, rel.length() - ".class".length()).replace('/', '.');
                        int lastDot = binaryName.lastIndexOf('.');
                        String pkg = lastDot > 0 ? binaryName.substring(0, lastDot) : "";
                        discoveredPackages.add(pkg);
                        if (!binaryName.contains("$")) {
                            discoveredTopLevelClasses.add(binaryName);
                        }
                    });
        }

        assertThat(discoveredPackages)
                .as("verity4j-api must own strictly io.verity4j.core.annotation and io.verity4j.core.effect")
                .containsExactlyInAnyOrderElementsOf(ALLOWED_API_PACKAGES);

        assertThat(discoveredPackages)
                .noneMatch(pkg -> pkg.contains("engine")
                        || pkg.contains("property")
                        || pkg.contains("purity")
                        || pkg.contains("internal")
                        || pkg.contains("temporal"));

        assertThat(discoveredTopLevelClasses)
                .as("verity4j-api must contain all io.verity4j.core.annotation.* types")
                .containsAll(EXPECTED_ANNOTATION_CLASSES);

        assertThat(discoveredTopLevelClasses)
                .as("verity4j-api must contain all io.verity4j.core.effect.* types")
                .containsAll(EXPECTED_EFFECT_CLASSES);
    }

    // -------------------------------------------------------------------------
    // REQ-P1-001: Zero compile or runtime third-party dependencies + anti-vacuous controls
    // -------------------------------------------------------------------------

    @Test
    void apiModuleDeclaresZeroThirdPartyCompileOrRuntimeDependencies() throws IOException {
        Path repoRoot = findRepoRoot();
        String apiBuildGradle = Files.readString(repoRoot.resolve("verity4j-api/build.gradle"));

        List<String> mainDependencyLines = findMainDependencyDeclarations(apiBuildGradle);
        assertThat(mainDependencyLines)
                .as("verity4j-api/build.gradle must declare zero main compile/runtime dependencies")
                .isEmpty();

        // Inspect all compiled main bytecode in verity4j-api to prove only java.* and own packages are referenced
        Path apiMainClasses = repoRoot.resolve("verity4j-api/build/classes/java/main");
        List<String> forbiddenBytecodeRefs = findForbiddenBytecodeClassReferences(apiMainClasses);
        assertThat(forbiddenBytecodeRefs)
                .as("verity4j-api main bytecode must reference only java.* and io.verity4j.core.{annotation,effect}.*")
                .isEmpty();

        // Inspect runtime classpath for any unexpected third-party production JARs
        List<String> classpathEntries =
                Arrays.asList(System.getProperty("java.class.path", "").split(java.io.File.pathSeparator));
        List<String> unexpectedThirdPartyJars = findUnexpectedThirdPartyClasspathEntries(classpathEntries);
        assertThat(unexpectedThirdPartyJars)
                .as("verity4j-api classpath must not contain third-party production libraries")
                .isEmpty();
    }

    @Test
    void antiVacuousControl_scannersDetectInjectedThirdPartyDependencies() throws IOException {
        // 1. Gradle build script scanner must flag injected compile/runtime dependency
        String fakeGradle = """
                plugins { id 'java-library' }
                dependencies {
                    implementation 'com.google.guava:guava:33.0.0-jre'
                    api 'io.temporal:temporal-sdk:1.27.0'
                }
                """;
        assertThat(findMainDependencyDeclarations(fakeGradle))
                .as("Gradle dependency scanner must detect injected main dependencies")
                .hasSize(2);

        // 2. Classpath scanner must flag injected third-party JARs
        List<String> fakeClasspath = List.of(
                "/fake/repo/verity4j-api/build/classes/java/main",
                "/fake/caches/junit-jupiter-api-5.11.4.jar",
                "/fake/caches/temporal-sdk-1.27.0.jar",
                "/fake/caches/archunit-1.3.0.jar");
        assertThat(findUnexpectedThirdPartyClasspathEntries(fakeClasspath))
                .as("Classpath scanner must flag injected third-party JARs")
                .containsExactlyInAnyOrder(
                        "/fake/caches/temporal-sdk-1.27.0.jar",
                        "/fake/caches/archunit-1.3.0.jar");

        // 3. Bytecode scanner must flag this test class (which references AssertJ/JUnit outside java.* & api)
        Path testClassesDir = findRepoRoot().resolve("verity4j-api/build/classes/java/test");
        assertThat(findForbiddenBytecodeClassReferences(testClassesDir))
                .as("Bytecode scanner must detect non-JDK/non-API class references in test bytecode")
                .isNotEmpty();
    }

    // -------------------------------------------------------------------------
    // Helpers
    // -------------------------------------------------------------------------

    static List<String> findMainDependencyDeclarations(String gradleScript) {
        String stripped = stripComments(gradleScript);
        List<String> matches = new ArrayList<>();
        Matcher matcher = MAIN_DEPENDENCY_PATTERN.matcher(stripped);
        while (matcher.find()) {
            int lineStart = stripped.lastIndexOf('\n', matcher.start()) + 1;
            int lineEnd = stripped.indexOf('\n', matcher.end());
            String line = (lineEnd == -1 ? stripped.substring(lineStart) : stripped.substring(lineStart, lineEnd)).trim();
            matches.add(line);
        }
        return matches;
    }

    static List<String> findUnexpectedThirdPartyClasspathEntries(List<String> entries) {
        List<String> unexpected = new ArrayList<>();
        for (String entry : entries) {
            if (entry == null || entry.isBlank()) {
                continue;
            }
            Path p = Path.of(entry);
            String fileName = p.getFileName() != null ? p.getFileName().toString() : entry;
            if (!fileName.endsWith(".jar")) {
                // Local build output directories (classes/resources) for verity4j-api are expected
                continue;
            }
            if (isAllowedTestInfrastructureJar(fileName) || fileName.startsWith("verity4j-api")) {
                continue;
            }
            unexpected.add(entry);
        }
        return unexpected;
    }

    private static boolean isAllowedTestInfrastructureJar(String jarName) {
        String lower = jarName.toLowerCase();
        return lower.startsWith("junit-")
                || lower.startsWith("assertj-")
                || lower.startsWith("byte-buddy-")
                || lower.startsWith("opentest4j-")
                || lower.startsWith("apiguardian-")
                || lower.startsWith("gradle-worker");
    }

    static List<String> findForbiddenBytecodeClassReferences(Path classesDir) throws IOException {
        List<String> violations = new ArrayList<>();
        try (Stream<Path> walk = Files.walk(classesDir)) {
            List<Path> classFiles = walk.filter(p -> Files.isRegularFile(p) && p.toString().endsWith(".class"))
                    .toList();
            for (Path classFile : classFiles) {
                Set<String> referencedClasses = readReferencedInternalClassNames(classFile);
                for (String internalName : referencedClasses) {
                    if (!internalName.startsWith("java/")
                            && !internalName.startsWith("io/verity4j/core/annotation/")
                            && !internalName.startsWith("io/verity4j/core/effect/")) {
                        violations.add(classesDir.relativize(classFile) + " -> " + internalName);
                    }
                }
            }
        }
        return violations;
    }

    static Set<String> readReferencedInternalClassNames(Path classFile) throws IOException {
        Map<Integer, String> utf8Pool = new HashMap<>();
        List<Integer> classNameIndices = new ArrayList<>();
        try (DataInputStream in = new DataInputStream(new BufferedInputStream(Files.newInputStream(classFile)))) {
            int magic = in.readInt();
            if (magic != 0xCAFEBABE) {
                throw new IOException("Not a valid class file: " + classFile);
            }
            in.readUnsignedShort(); // minor
            in.readUnsignedShort(); // major
            int cpCount = in.readUnsignedShort();
            for (int i = 1; i < cpCount; i++) {
                int tag = in.readUnsignedByte();
                switch (tag) {
                    case 1 -> utf8Pool.put(i, in.readUTF());
                    case 3, 4, 9, 10, 11, 12, 17, 18 -> in.skipBytes(4);
                    case 5, 6 -> {
                        in.skipBytes(8);
                        i++; // Long and Double occupy two constant pool entries
                    }
                    case 7 -> classNameIndices.add(in.readUnsignedShort());
                    case 8, 16, 19, 20 -> in.skipBytes(2);
                    case 15 -> in.skipBytes(3);
                    default -> throw new IOException("Unsupported constant pool tag " + tag + " in " + classFile);
                }
            }
        }
        Set<String> result = new LinkedHashSet<>();
        for (int idx : classNameIndices) {
            String raw = utf8Pool.get(idx);
            if (raw == null) {
                continue;
            }
            String unwrapped = unwrapArrayDescriptor(raw);
            if (unwrapped != null) {
                result.add(unwrapped);
            }
        }
        return result;
    }

    private static String unwrapArrayDescriptor(String name) {
        if (!name.startsWith("[")) {
            return name;
        }
        int i = 0;
        while (i < name.length() && name.charAt(i) == '[') {
            i++;
        }
        if (i < name.length() && name.charAt(i) == 'L' && name.endsWith(";")) {
            return name.substring(i + 1, name.length() - 1);
        }
        return null; // Primitive array (e.g. [I, [B)
    }

    private static String stripComments(String text) {
        String withoutBlock = text.replaceAll("(?s)/\\*.*?\\*/", "");
        return withoutBlock.replaceAll("(?m)//.*$", "");
    }

    static Path findRepoRoot() {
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
