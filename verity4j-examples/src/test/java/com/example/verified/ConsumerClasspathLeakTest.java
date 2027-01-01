package com.example.verified;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.BufferedInputStream;
import java.io.DataInputStream;
import java.io.File;
import java.io.IOException;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import javax.tools.Diagnostic;
import javax.tools.DiagnosticCollector;
import javax.tools.JavaCompiler;
import javax.tools.JavaFileObject;
import javax.tools.SimpleJavaFileObject;
import javax.tools.StandardJavaFileManager;
import javax.tools.ToolProvider;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Phase 1 RED consumer-side verification tests for REQ-P1-002 (and REQ-P1-001):
 * Proves ArchUnit is never exposed via {@code api} from {@code verity4j-core} or
 * {@code verity4j-temporal-testing}, that a consumer depending on {@code verity4j-core}
 * compiles cleanly without ArchUnit on its compile classpath while failing to import
 * ArchUnit types, and that a pure spec consumer compiles against {@code verity4j-api} alone.
 */
class ConsumerClasspathLeakTest {

    @Test
    void coreAndTemporalTestingDoNotExposeArchUnitViaApi() throws IOException {
        Path repoRoot = findRepoRoot();
        String coreBuild = stripComments(Files.readString(repoRoot.resolve("verity4j-core/build.gradle")));
        String temporalTestingBuild =
                stripComments(Files.readString(repoRoot.resolve("verity4j-temporal-testing/build.gradle")));
        String examplesBuild = stripComments(Files.readString(repoRoot.resolve("verity4j-examples/build.gradle")));

        assertThat(exposesArchUnitAsApi(coreBuild))
                .as("verity4j-core/build.gradle must NOT expose ArchUnit via api or compileOnlyApi")
                .isFalse();

        assertThat(coreBuild)
                .as("verity4j-core/build.gradle must declare ArchUnit with implementation scope")
                .containsPattern("(?m)^\\s*implementation\\s+['\"]com\\.tngtech\\.archunit:archunit:[^'\"]+['\"]");

        assertThat(exposesArchUnitAsApi(temporalTestingBuild))
                .as("verity4j-temporal-testing/build.gradle must NOT expose ArchUnit via api")
                .isFalse();

        assertThat(Pattern.compile("(?m)^\\s*(?:api|implementation)\\s+.*com\\.tngtech\\.archunit")
                        .matcher(examplesBuild)
                        .find())
                .as("verity4j-examples production scope must not depend on ArchUnit")
                .isFalse();
    }

    @Test
    void antiVacuousControl_archUnitApiLeakDetectorFlagsApiArchUnit() {
        String leakyCoreGradle = """
                plugins { id 'java-library' }
                dependencies {
                    api 'com.tngtech.archunit:archunit:1.3.0'
                }
                """;
        String cleanCoreGradle = """
                plugins { id 'java-library' }
                dependencies {
                    api project(':verity4j-api')
                    implementation 'com.tngtech.archunit:archunit:1.3.0'
                }
                """;

        assertThat(exposesArchUnitAsApi(leakyCoreGradle))
                .as("Anti-vacuous control: api ArchUnit must be flagged as a leak")
                .isTrue();
        assertThat(exposesArchUnitAsApi(cleanCoreGradle))
                .as("implementation ArchUnit must not be flagged as an api leak")
                .isFalse();
    }

    @Test
    void pureSpecConsumerCompilesAgainstApiModuleAlone(@TempDir Path tempOut) {
        Path repoRoot = findRepoRoot();
        Path apiClasses = repoRoot.resolve("verity4j-api/build/classes/java/main");
        assertThat(apiClasses).isDirectory();

        String pureSpecSource = """
                package consumer.spec;

                import io.verity4j.core.annotation.Action;
                import io.verity4j.core.annotation.Fairness;
                import io.verity4j.core.annotation.InitialState;
                import io.verity4j.core.annotation.VerifiedWorkflow;
                import io.verity4j.core.effect.Effect;
                import io.verity4j.core.effect.ObservedStep;
                import io.verity4j.core.effect.StepResult;
                import java.util.List;

                @VerifiedWorkflow(name = "PureSpecConsumer")
                public final class PureSpecConsumer {
                    public record Ping() implements Effect {}

                    @InitialState
                    public String init() { return "IDLE"; }

                    @Action(fairness = Fairness.WEAK)
                    public StepResult<String, Effect> ping(String state) {
                        ObservedStep<String> obs = ObservedStep.of("ping", "DONE", List.of(new Ping()));
                        return StepResult.of(obs.resultingState(), obs.emittedEffects(), obs.note());
                    }
                }
                """;

        CompilationOutcome outcome = compileInMemory(
                "consumer.spec.PureSpecConsumer",
                pureSpecSource,
                List.of(apiClasses),
                tempOut);

        assertThat(outcome.success())
                .as("Pure spec consumer must compile against verity4j-api alone; diagnostics: %s", outcome.errors())
                .isTrue();
    }

    @Test
    void coreConsumerCompilesWithoutArchUnitAndCannotImportArchUnit(@TempDir Path tempOut) {
        Path repoRoot = findRepoRoot();
        Path apiClasses = repoRoot.resolve("verity4j-api/build/classes/java/main");
        Path coreClasses = repoRoot.resolve("verity4j-core/build/classes/java/main");
        assertThat(apiClasses).isDirectory();
        assertThat(coreClasses).isDirectory();

        // 1. Positive consumer: uses verity4j-core public API (PurityRules, JavaModelChecker) + verity4j-api
        //    with ZERO ArchUnit JAR on the compile classpath.
        String cleanConsumerSource = """
                package consumer.core;

                import io.verity4j.core.effect.ObservedStep;
                import io.verity4j.core.engine.JavaModelChecker;
                import io.verity4j.core.purity.PurityRules;

                public final class CleanCoreConsumer {
                    public void verify(String pkg) {
                        PurityRules.forPackage(pkg).forbidPackages("io.temporal..").check();
                        ObservedStep<String> step = ObservedStep.of("start", "RUNNING");
                        JavaModelChecker.class.getName();
                        step.emittedEffects();
                    }
                }
                """;

        CompilationOutcome positiveOutcome = compileInMemory(
                "consumer.core.CleanCoreConsumer",
                cleanConsumerSource,
                List.of(apiClasses, coreClasses),
                tempOut.resolve("positive"));

        assertThat(positiveOutcome.success())
                .as("Consumer using verity4j-core public API must compile with zero ArchUnit JAR; diagnostics: %s",
                        positiveOutcome.errors())
                .isTrue();

        // 2. Negative consumer: attempts to import ArchUnit on that exact same compile classpath -> MUST FAIL
        String archUnitImportingConsumer = """
                package consumer.core;

                import com.tngtech.archunit.core.domain.JavaClasses;

                public final class LeakyArchUnitConsumer {
                    public JavaClasses shouldNotCompile() {
                        return null;
                    }
                }
                """;

        CompilationOutcome negativeOutcome = compileInMemory(
                "consumer.core.LeakyArchUnitConsumer",
                archUnitImportingConsumer,
                List.of(apiClasses, coreClasses),
                tempOut.resolve("negative"));

        assertThat(negativeOutcome.success())
                .as("Consumer importing com.tngtech.archunit.* must fail to compile against verity4j-core compile API")
                .isFalse();
        assertThat(negativeOutcome.errors())
                .anyMatch(msg -> msg.contains("com.tngtech.archunit"));
    }

    @Test
    void examplesMainBytecodeHasZeroArchUnitReferences() throws IOException {
        Path repoRoot = findRepoRoot();
        Path examplesMainClasses = repoRoot.resolve("verity4j-examples/build/classes/java/main");
        assertThat(examplesMainClasses).isDirectory();

        List<String> archUnitRefs = new ArrayList<>();
        try (Stream<Path> walk = Files.walk(examplesMainClasses)) {
            List<Path> classFiles = walk
                    .filter(p -> Files.isRegularFile(p) && p.toString().endsWith(".class"))
                    .toList();
            for (Path classFile : classFiles) {
                for (String internalName : readReferencedInternalClassNames(classFile)) {
                    if (internalName.startsWith("com/tngtech/archunit/")) {
                        archUnitRefs.add(examplesMainClasses.relativize(classFile) + " -> " + internalName);
                    }
                }
            }
        }

        assertThat(archUnitRefs)
                .as("verity4j-examples main bytecode must never reference ArchUnit")
                .isEmpty();
    }

    // -------------------------------------------------------------------------
    // Helpers
    // -------------------------------------------------------------------------

    private record CompilationOutcome(boolean success, List<String> errors) {}

    private static CompilationOutcome compileInMemory(
            String className, String sourceCode, List<Path> classpathEntries, Path outputDir) {
        JavaCompiler compiler = ToolProvider.getSystemJavaCompiler();
        assertThat(compiler).as("JDK JavaCompiler must be available").isNotNull();

        try {
            Files.createDirectories(outputDir);
        } catch (IOException e) {
            throw new IllegalStateException("Failed to create temp output dir", e);
        }

        DiagnosticCollector<JavaFileObject> diagnostics = new DiagnosticCollector<>();
        String classpath = classpathEntries.stream()
                .map(p -> p.toAbsolutePath().toString())
                .reduce((a, b) -> a + File.pathSeparator + b)
                .orElse("");

        List<String> options = List.of("--release", "21", "-classpath", classpath, "-d", outputDir.toString());
        JavaFileObject sourceObject = new InMemorySourceFile(className, sourceCode);

        try (StandardJavaFileManager fileManager = compiler.getStandardFileManager(diagnostics, null, null)) {
            Boolean result = compiler.getTask(null, fileManager, diagnostics, options, null, List.of(sourceObject))
                    .call();
            List<String> errors = diagnostics.getDiagnostics().stream()
                    .filter(d -> d.getKind() == Diagnostic.Kind.ERROR)
                    .map(d -> d.getMessage(null))
                    .toList();
            return new CompilationOutcome(Boolean.TRUE.equals(result), errors);
        } catch (IOException e) {
            throw new IllegalStateException("Compilation failed with IOException", e);
        }
    }

    private static final class InMemorySourceFile extends SimpleJavaFileObject {
        private final String code;

        InMemorySourceFile(String className, String code) {
            super(URI.create("string:///" + className.replace('.', '/') + Kind.SOURCE.extension), Kind.SOURCE);
            this.code = code;
        }

        @Override
        public CharSequence getCharContent(boolean ignoreEncodingErrors) {
            return code;
        }
    }

    private static boolean exposesArchUnitAsApi(String strippedBuildGradle) {
        return Pattern.compile("(?m)^\\s*(?:api|compileOnlyApi)\\s+.*com\\.tngtech\\.archunit")
                .matcher(strippedBuildGradle)
                .find();
    }

    private static Set<String> readReferencedInternalClassNames(Path classFile) throws IOException {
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
                        i++;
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
            if (raw.startsWith("[")) {
                int i = 0;
                while (i < raw.length() && raw.charAt(i) == '[') {
                    i++;
                }
                if (i < raw.length() && raw.charAt(i) == 'L' && raw.endsWith(";")) {
                    result.add(raw.substring(i + 1, raw.length() - 1));
                }
            } else {
                result.add(raw);
            }
        }
        return result;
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
