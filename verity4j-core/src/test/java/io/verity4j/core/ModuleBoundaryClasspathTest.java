package io.verity4j.core;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.tngtech.archunit.core.domain.JavaClass;
import com.tngtech.archunit.core.domain.JavaClasses;
import com.tngtech.archunit.lang.ArchRule;
import java.io.IOException;
import java.lang.annotation.Annotation;
import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.GenericArrayType;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.lang.reflect.ParameterizedType;
import java.lang.reflect.Type;
import java.lang.reflect.TypeVariable;
import java.lang.reflect.WildcardType;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;

/**
 * Phase 1 RED contract tests for REQ-P1-001 and REQ-P1-002:
 * {@code verity4j-core} module boundaries, ArchUnit non-leakage on public API and compile
 * classpath, Temporal absence, and {@code verity4j-api} zero-dependency invariant.
 */
class ModuleBoundaryClasspathTest {

    private static final String ARCHUNIT_PREFIX = "com.tngtech.archunit.";
    private static final String TEMPORAL_PREFIX = "io.temporal.";

    private static final Set<String> EXPECTED_CORE_PACKAGES = Set.of(
            "io.verity4j.core.engine",
            "io.verity4j.core.property",
            "io.verity4j.core.purity",
            "io.verity4j.core.internal");

    /**
     * Synthetic fixture intentionally leaking ArchUnit types in public/protected signatures
     * to prove the reflection-based API surface scanner is non-vacuous.
     */
    @SuppressWarnings("unused")
    public static class SyntheticArchUnitLeakFixture {
        public JavaClass leakedField;

        public ArchRule leakedReturnType() {
            return null;
        }

        protected List<JavaClasses> leakedGenericMethod(JavaClass param) {
            return List.of();
        }
    }

    // -------------------------------------------------------------------------
    // REQ-P1-002: No ArchUnit leak on verity4j-core public/protected API surface
    // -------------------------------------------------------------------------

    @Test
    void corePublicApiSurfaceNeverExposesArchUnitOrTemporalTypes() throws Exception {
        Path repoRoot = findRepoRoot();
        Path coreMainClasses = repoRoot.resolve("verity4j-core/build/classes/java/main");
        assertThat(coreMainClasses).isDirectory();

        List<String> archUnitLeaks = new ArrayList<>();
        List<String> temporalLeaks = new ArrayList<>();
        int scannedPublicClasses = 0;

        for (String className : discoverClassNames(coreMainClasses)) {
            Class<?> clazz = Class.forName(className, false, getClass().getClassLoader());
            if (!Modifier.isPublic(clazz.getModifiers())) {
                continue;
            }
            scannedPublicClasses++;
            archUnitLeaks.addAll(findPublicApiTypeLeaks(clazz, ARCHUNIT_PREFIX));
            temporalLeaks.addAll(findPublicApiTypeLeaks(clazz, TEMPORAL_PREFIX));
        }

        assertThat(scannedPublicClasses)
                .as("Scanner must inspect a non-empty set of public classes in verity4j-core")
                .isGreaterThan(5);
        assertThat(archUnitLeaks)
                .as("verity4j-core public/protected API must never expose com.tngtech.archunit.* types")
                .isEmpty();
        assertThat(temporalLeaks)
                .as("verity4j-core public/protected API must never expose io.temporal.* types")
                .isEmpty();
    }

    @Test
    void antiVacuousControl_publicApiScannerDetectsSyntheticArchUnitLeakFixture() {
        List<String> leaks = findPublicApiTypeLeaks(SyntheticArchUnitLeakFixture.class, ARCHUNIT_PREFIX);

        assertThat(leaks)
                .as("Public API scanner must detect leaked field, return type, generic return, and parameter types")
                .anyMatch(s -> s.contains("leakedField") && s.contains("com.tngtech.archunit.core.domain.JavaClass"))
                .anyMatch(s -> s.contains("leakedReturnType") && s.contains("com.tngtech.archunit.lang.ArchRule"))
                .anyMatch(s -> s.contains("leakedGenericMethod") && s.contains("com.tngtech.archunit.core.domain.JavaClasses"))
                .anyMatch(s -> s.contains("leakedGenericMethod") && s.contains("com.tngtech.archunit.core.domain.JavaClass"));
    }

    // -------------------------------------------------------------------------
    // REQ-P1-002: verity4j-core Gradle dependency scoping & Temporal absence
    // -------------------------------------------------------------------------

    @Test
    void coreBuildGradleUsesImplementationForArchUnitApiForApiModuleAndZeroTemporal() throws IOException {
        Path repoRoot = findRepoRoot();
        String buildGradle = stripComments(Files.readString(repoRoot.resolve("verity4j-core/build.gradle")));

        assertThat(buildGradle)
                .as("verity4j-core must expose verity4j-api via api project(':verity4j-api')")
                .containsPattern("(?m)^\\s*api\\s+project\\s*\\(\\s*['\"]:verity4j-api['\"]\\s*\\)");

        assertThat(buildGradle)
                .as("verity4j-core must depend on ArchUnit via implementation (never api)")
                .containsPattern("(?m)^\\s*implementation\\s+['\"]com\\.tngtech\\.archunit:archunit:[^'\"]+['\"]");

        assertThat(hasLeakedApiArchUnit(buildGradle))
                .as("verity4j-core must NOT expose ArchUnit via api or compileOnlyApi")
                .isFalse();

        assertThat(buildGradle)
                .as("verity4j-core/build.gradle must remain completely free of io.temporal dependencies")
                .doesNotContain("io.temporal");
    }

    @Test
    void coreRuntimeClasspathHasZeroTemporalDependencies() {
        List<String> classpathEntries =
                Arrays.asList(System.getProperty("java.class.path", "").split(java.io.File.pathSeparator));

        List<String> temporalJars = classpathEntries.stream()
                .filter(entry -> !entry.isBlank())
                .filter(entry -> {
                    Path p = Path.of(entry);
                    String fileName = p.getFileName() != null ? p.getFileName().toString().toLowerCase() : "";
                    return fileName.endsWith(".jar") && fileName.contains("temporal");
                })
                .toList();

        assertThat(temporalJars)
                .as("verity4j-core runtime classpath must contain zero Temporal JARs")
                .isEmpty();

        assertThatThrownBy(() -> Class.forName("io.temporal.workflow.Workflow"))
                .as("io.temporal.workflow.Workflow must not be loadable on verity4j-core classpath")
                .isInstanceOf(ClassNotFoundException.class);
    }

    // -------------------------------------------------------------------------
    // REQ-P1-001: Package ownership split between verity4j-api and verity4j-core
    // -------------------------------------------------------------------------

    @Test
    void coreMainClassesOwnOnlyCorePackagesAndDoNotDuplicateApiTypes() throws IOException {
        Path repoRoot = findRepoRoot();
        Path coreMainClasses = repoRoot.resolve("verity4j-core/build/classes/java/main");
        assertThat(coreMainClasses).isDirectory();

        Set<String> packages = new TreeSet<>();
        List<String> classNames = discoverClassNames(coreMainClasses);
        for (String name : classNames) {
            int lastDot = name.lastIndexOf('.');
            if (lastDot > 0) {
                packages.add(name.substring(0, lastDot));
            }
        }

        assertThat(packages)
                .as("verity4j-core must own only engine, property, purity, and internal packages (not annotation or effect)")
                .containsExactlyInAnyOrderElementsOf(EXPECTED_CORE_PACKAGES);

        assertThat(classNames)
                .as("Legacy io.verity4j.core.engine.ObservedStep must be removed in favor of io.verity4j.core.effect.ObservedStep in verity4j-api")
                .doesNotContain("io.verity4j.core.engine.ObservedStep");
    }

    @Test
    void apiModuleBuildHasZeroThirdPartyDependenciesWithAntiVacuousControl() throws IOException {
        Path repoRoot = findRepoRoot();
        String apiBuildGradle = stripComments(Files.readString(repoRoot.resolve("verity4j-api/build.gradle")));

        assertThat(findMainGradleDependencies(apiBuildGradle))
                .as("verity4j-api/build.gradle must have zero compile/runtime third-party dependencies")
                .isEmpty();

        // Anti-vacuous control: synthetic third-party dependency MUST be detected
        String poisoned = """
                plugins { id 'java-library' }
                dependencies {
                    api 'com.tngtech.archunit:archunit:1.3.0'
                }
                """;
        assertThat(findMainGradleDependencies(poisoned))
                .as("Anti-vacuous control: main dependency scanner must flag injected third-party dependency")
                .isNotEmpty();
        assertThat(hasLeakedApiArchUnit(poisoned))
                .as("Anti-vacuous control: api ArchUnit detector must flag api ArchUnit declaration")
                .isTrue();
    }

    // -------------------------------------------------------------------------
    // Helpers
    // -------------------------------------------------------------------------

    static List<String> findPublicApiTypeLeaks(Class<?> clazz, String forbiddenPrefix) {
        List<String> leaks = new ArrayList<>();

        inspectType(clazz.getGenericSuperclass(), clazz.getName() + " extends", forbiddenPrefix, leaks, new HashSet<>());
        for (Type iface : clazz.getGenericInterfaces()) {
            inspectType(iface, clazz.getName() + " implements", forbiddenPrefix, leaks, new HashSet<>());
        }
        inspectAnnotations(clazz.getAnnotations(), clazz.getName(), forbiddenPrefix, leaks);

        for (Field field : clazz.getDeclaredFields()) {
            if (!isPublicOrProtected(field.getModifiers()) || field.isSynthetic()) {
                continue;
            }
            String location = clazz.getName() + "#" + field.getName();
            inspectType(field.getGenericType(), location, forbiddenPrefix, leaks, new HashSet<>());
            inspectAnnotations(field.getAnnotations(), location, forbiddenPrefix, leaks);
        }

        for (Constructor<?> ctor : clazz.getDeclaredConstructors()) {
            if (!isPublicOrProtected(ctor.getModifiers()) || ctor.isSynthetic()) {
                continue;
            }
            String location = clazz.getName() + ".<init>";
            for (Type param : ctor.getGenericParameterTypes()) {
                inspectType(param, location + " param", forbiddenPrefix, leaks, new HashSet<>());
            }
            for (Type ex : ctor.getGenericExceptionTypes()) {
                inspectType(ex, location + " throws", forbiddenPrefix, leaks, new HashSet<>());
            }
            inspectAnnotations(ctor.getAnnotations(), location, forbiddenPrefix, leaks);
        }

        for (Method method : clazz.getDeclaredMethods()) {
            if (!isPublicOrProtected(method.getModifiers()) || method.isSynthetic() || method.isBridge()) {
                continue;
            }
            String location = clazz.getName() + "#" + method.getName();
            inspectType(method.getGenericReturnType(), location + " return", forbiddenPrefix, leaks, new HashSet<>());
            for (Type param : method.getGenericParameterTypes()) {
                inspectType(param, location + " param", forbiddenPrefix, leaks, new HashSet<>());
            }
            for (Type ex : method.getGenericExceptionTypes()) {
                inspectType(ex, location + " throws", forbiddenPrefix, leaks, new HashSet<>());
            }
            for (TypeVariable<Method> tv : method.getTypeParameters()) {
                for (Type bound : tv.getBounds()) {
                    inspectType(bound, location + " typeParam<" + tv.getName() + ">", forbiddenPrefix, leaks, new HashSet<>());
                }
            }
            inspectAnnotations(method.getAnnotations(), location, forbiddenPrefix, leaks);
        }

        return leaks;
    }

    private static void inspectAnnotations(
            Annotation[] annotations, String location, String forbiddenPrefix, List<String> leaks) {
        for (Annotation annotation : annotations) {
            String name = annotation.annotationType().getName();
            if (name.startsWith(forbiddenPrefix)) {
                leaks.add(location + " @" + name);
            }
        }
    }

    private static void inspectType(
            Type type, String location, String forbiddenPrefix, List<String> leaks, Set<Type> visited) {
        if (type == null || !visited.add(type)) {
            return;
        }
        if (type instanceof Class<?> raw) {
            if (raw.isArray()) {
                inspectType(raw.getComponentType(), location, forbiddenPrefix, leaks, visited);
            } else if (raw.getName().startsWith(forbiddenPrefix)) {
                leaks.add(location + " -> " + raw.getName());
            }
        } else if (type instanceof ParameterizedType pt) {
            inspectType(pt.getRawType(), location, forbiddenPrefix, leaks, visited);
            inspectType(pt.getOwnerType(), location, forbiddenPrefix, leaks, visited);
            for (Type arg : pt.getActualTypeArguments()) {
                inspectType(arg, location, forbiddenPrefix, leaks, visited);
            }
        } else if (type instanceof WildcardType wt) {
            for (Type upper : wt.getUpperBounds()) {
                inspectType(upper, location, forbiddenPrefix, leaks, visited);
            }
            for (Type lower : wt.getLowerBounds()) {
                inspectType(lower, location, forbiddenPrefix, leaks, visited);
            }
        } else if (type instanceof GenericArrayType gat) {
            inspectType(gat.getGenericComponentType(), location, forbiddenPrefix, leaks, visited);
        } else if (type instanceof TypeVariable<?> tv) {
            for (Type bound : tv.getBounds()) {
                inspectType(bound, location, forbiddenPrefix, leaks, visited);
            }
        }
    }

    private static boolean isPublicOrProtected(int modifiers) {
        return Modifier.isPublic(modifiers) || Modifier.isProtected(modifiers);
    }

    private static List<String> discoverClassNames(Path classesDir) throws IOException {
        List<String> names = new ArrayList<>();
        try (Stream<Path> walk = Files.walk(classesDir)) {
            walk.filter(p -> Files.isRegularFile(p) && p.toString().endsWith(".class"))
                    .forEach(p -> {
                        String rel = classesDir.relativize(p).toString().replace('\\', '/');
                        if (!rel.equals("module-info.class")) {
                            names.add(rel.substring(0, rel.length() - ".class".length()).replace('/', '.'));
                        }
                    });
        }
        return names;
    }

    private static boolean hasLeakedApiArchUnit(String strippedBuildGradle) {
        return Pattern.compile("(?m)^\\s*(?:api|compileOnlyApi)\\s+.*com\\.tngtech\\.archunit")
                .matcher(strippedBuildGradle)
                .find();
    }

    private static List<String> findMainGradleDependencies(String strippedBuildGradle) {
        List<String> results = new ArrayList<>();
        var matcher = Pattern.compile("(?m)^\\s*(api|implementation|compileOnly|compileOnlyApi|runtimeOnly)\\s*(?:\\(|\\s+['\"])")
                .matcher(strippedBuildGradle);
        while (matcher.find()) {
            results.add(matcher.group(0).trim());
        }
        return results;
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
