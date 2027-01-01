package io.verity4j.core.purity;

import static com.tngtech.archunit.core.domain.JavaClass.Predicates.resideInAnyPackage;
import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.classes;
import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.fields;
import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noClasses;

import com.tngtech.archunit.base.DescribedPredicate;
import com.tngtech.archunit.core.domain.JavaAccess;
import com.tngtech.archunit.core.domain.JavaClass;
import com.tngtech.archunit.core.domain.JavaClasses;
import com.tngtech.archunit.core.domain.JavaCodeUnit;
import com.tngtech.archunit.core.domain.JavaCodeUnitAccess;
import com.tngtech.archunit.core.domain.JavaConstructorCall;
import com.tngtech.archunit.core.domain.JavaField;
import com.tngtech.archunit.core.domain.JavaFieldAccess;
import com.tngtech.archunit.core.domain.JavaMethodCall;
import com.tngtech.archunit.core.domain.JavaModifier;
import com.tngtech.archunit.core.importer.ClassFileImporter;
import com.tngtech.archunit.lang.ArchCondition;
import com.tngtech.archunit.lang.ArchRule;
import com.tngtech.archunit.lang.ConditionEvents;
import com.tngtech.archunit.lang.SimpleConditionEvent;
import io.verity4j.core.annotation.VerifiedWorkflow;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.Executor;

/**
 * Framework-agnostic ArchUnit architectural purity guard enforcing Blood-inspired pure workflow
 * specifications.
 */
public final class PurityRules {

    private static final String[] FORBIDDEN_PACKAGES = {
        "java.io..",
        "java.nio.file..",
        "java.net..",
        "java.sql..",
        "java.util.concurrent.atomic..",
        "java.util.concurrent.locks..",
        "java.util.random.."
    };

    private static final Set<String> FORBIDDEN_EXACT_CLASSES = Set.of(
            "java.util.Random",
            "java.security.SecureRandom",
            "java.util.SplittableRandom",
            "java.util.Date",
            "java.util.concurrent.ThreadLocalRandom",
            "java.util.concurrent.CompletableFuture",
            "java.util.concurrent.Executors",
            "java.lang.ProcessBuilder",
            "java.lang.Runtime",
            "java.lang.ThreadLocal",
            "java.lang.Thread");

    private static final Set<String> MUTABLE_CONCRETE_TYPES = Set.of(
            "java.lang.StringBuilder",
            "java.lang.StringBuffer",
            "java.util.BitSet",
            "java.util.ArrayList",
            "java.util.LinkedList",
            "java.util.Vector",
            "java.util.Stack",
            "java.util.ArrayDeque",
            "java.util.PriorityQueue",
            "java.util.concurrent.CopyOnWriteArrayList",
            "java.util.HashSet",
            "java.util.LinkedHashSet",
            "java.util.TreeSet",
            "java.util.concurrent.CopyOnWriteArraySet",
            "java.util.concurrent.ConcurrentSkipListSet",
            "java.util.HashMap",
            "java.util.LinkedHashMap",
            "java.util.TreeMap",
            "java.util.Hashtable",
            "java.util.IdentityHashMap",
            "java.util.WeakHashMap",
            "java.util.EnumMap",
            "java.util.EnumSet",
            "java.util.concurrent.ConcurrentHashMap",
            "java.util.concurrent.ConcurrentSkipListMap",
            "java.util.concurrent.ConcurrentLinkedQueue",
            "java.util.concurrent.ConcurrentLinkedDeque",
            "java.util.concurrent.LinkedBlockingQueue",
            "java.util.concurrent.ArrayBlockingQueue");

    private static final Map<String, Set<String>> FORBIDDEN_EXACT_METHODS = Map.ofEntries(
            Map.entry(
                    "java.lang.System",
                    Set.of(
                            "currentTimeMillis",
                            "nanoTime",
                            "getenv",
                            "getProperty",
                            "setProperty",
                            "clearProperty",
                            "exit",
                            "identityHashCode")),
            Map.entry("java.lang.Math", Set.of("random")),
            Map.entry("java.lang.StrictMath", Set.of("random")),
            Map.entry("java.util.UUID", Set.of("randomUUID")),
            Map.entry("java.time.Instant", Set.of("now")),
            Map.entry("java.time.LocalDateTime", Set.of("now")),
            Map.entry("java.time.LocalDate", Set.of("now")),
            Map.entry("java.time.LocalTime", Set.of("now")),
            Map.entry("java.time.ZonedDateTime", Set.of("now")),
            Map.entry("java.time.OffsetDateTime", Set.of("now")),
            Map.entry(
                    "java.lang.Thread",
                    Set.of(
                            "sleep",
                            "start",
                            "startVirtualThread",
                            "ofVirtual",
                            "ofPlatform",
                            "currentThread",
                            "yield")));

    private static final Map<String, Set<String>> FORBIDDEN_EXACT_FIELDS =
            Map.of("java.lang.System", Set.of("out", "err", "in"));

    private PurityRules() {}

    public static PurityRuleBuilder forPackage(String specPackage) {
        return new PurityRuleBuilder(specPackage);
    }

    public static final class PurityRuleBuilder {
        private final String specPackage;
        private final List<String> additionalForbiddenPackages = new ArrayList<>();
        private final Set<Class<?>> allowedAdditionalValueTypes = new LinkedHashSet<>();

        private PurityRuleBuilder(String specPackage) {
            this.specPackage = specPackage;
        }

        public PurityRuleBuilder forbidPackages(String... packagePatterns) {
            if (packagePatterns == null) {
                throw new IllegalArgumentException("packagePatterns must not be null");
            }
            for (String pattern : packagePatterns) {
                if (pattern == null || pattern.isBlank()) {
                    throw new IllegalArgumentException("Forbidden package pattern must not be null or blank");
                }
                additionalForbiddenPackages.add(pattern);
            }
            return this;
        }

        public PurityRuleBuilder allowAdditionalValueTypes(Class<?>... types) {
            if (types == null) {
                throw new IllegalArgumentException("types must not be null");
            }
            for (Class<?> type : types) {
                if (type == null) {
                    throw new IllegalArgumentException("Allowed value type must not be null");
                }
                allowedAdditionalValueTypes.add(type);
            }
            return this;
        }

        public void check() {
            executeCheck(specPackage, additionalForbiddenPackages, allowedAdditionalValueTypes);
        }
    }

    public static void assertVerifiedWorkflowPurity(String specPackage) {
        forPackage(specPackage).check();
    }

    private static void executeCheck(
            String specPackage,
            List<String> additionalForbiddenPackages,
            Set<Class<?>> allowedAdditionalValueTypes) {
        if (specPackage == null || specPackage.isBlank()) {
            throw new IllegalArgumentException("specPackage must not be null or blank");
        }
        JavaClasses imported = new ClassFileImporter().importPackages(specPackage);
        if (imported.isEmpty()) {
            throw new AssertionError("No classes found in verified workflow package: " + specPackage);
        }

        // Rule 1: No dependencies on base forbidden packages, impure utility classes, ThreadLocal/Executor/Thread subtypes, or Thread.Builder
        DescribedPredicate<JavaClass> forbiddenBaseTargets = resideInAnyPackage(FORBIDDEN_PACKAGES)
                .or(assignableToResolved(ThreadLocal.class))
                .or(assignableToResolved(Executor.class))
                .or(assignableToResolved(Thread.class))
                .or(new DescribedPredicate<>("be java.lang.Thread$Builder*") {
                    @Override
                    public boolean test(JavaClass input) {
                        return input.getName().startsWith("java.lang.Thread$Builder");
                    }
                })
                .or(new DescribedPredicate<>("be one of forbidden impure classes " + FORBIDDEN_EXACT_CLASSES) {
                    @Override
                    public boolean test(JavaClass input) {
                        return FORBIDDEN_EXACT_CLASSES.contains(input.getName());
                    }
                });

        ArchRule forbiddenPackagesAndTypes = noClasses()
                .should().dependOnClassesThat(forbiddenBaseTargets)
                .because("Verified workflow specs in '" + specPackage
                        + "' must remain pure and free of I/O, network, SQL, legacy Date, async, atomics, locks, "
                        + "executors, Thread, ProcessBuilder, Runtime, ThreadLocal, and RNG APIs");

        // Rule 2: No nondeterministic or side-effecting method calls, constructor calls, method references, or System I/O field accesses
        ArchRule noNondeterministicCalls = classes()
                .should(notInvokeOrReferenceImpureMethods())
                .because("Verified workflow specs in '" + specPackage
                        + "' must not invoke or reference nondeterministic clocks, RNG, env/system properties, "
                        + "System.out/err/in, Thread APIs, or concurrency primitives");

        // Rule 3a: Stateless @VerifiedWorkflow classes (final & immutable field types only)
        ArchRule statelessVerifiedWorkflowFields = fields()
                .that().areDeclaredInClassesThat().areAnnotatedWith(VerifiedWorkflow.class)
                .and().doNotHaveModifier(JavaModifier.SYNTHETIC)
                .should(beFinalAndImmutableField())
                .allowEmptyShould(true)
                .because("@VerifiedWorkflow classes must be stateless (final, non-mutable fields only)");

        // Rule 3b: Constructors (<init>) and static initializers (<clinit>) on @VerifiedWorkflow
        // must not instantiate mutable collection/map/builder containers
        ArchRule noMutableContainersInInit = classes()
                .that().areAnnotatedWith(VerifiedWorkflow.class)
                .should(notConstructMutableContainersInInitializers())
                .allowEmptyShould(true)
                .because("@VerifiedWorkflow constructors and static initializers must not allocate mutable containers");

        forbiddenPackagesAndTypes.check(imported);
        noNondeterministicCalls.check(imported);
        statelessVerifiedWorkflowFields.check(imported);
        noMutableContainersInInit.check(imported);

        // Rule 4: Caller-supplied forbidden packages, respecting allowAdditionalValueTypes
        if (!additionalForbiddenPackages.isEmpty()) {
            String[] patterns = additionalForbiddenPackages.toArray(String[]::new);
            DescribedPredicate<JavaClass> customForbidden = resideInAnyPackage(patterns);
            if (!allowedAdditionalValueTypes.isEmpty()) {
                DescribedPredicate<JavaClass> whitelisted = DescribedPredicate.alwaysFalse();
                for (Class<?> allowedType : allowedAdditionalValueTypes) {
                    whitelisted = whitelisted.or(JavaClass.Predicates.equivalentTo(allowedType));
                }
                customForbidden = customForbidden.and(DescribedPredicate.not(whitelisted));
            }
            ArchRule customForbiddenRule = noClasses()
                    .should().dependOnClassesThat(customForbidden)
                    .because("Verified workflow specs in '" + specPackage
                            + "' must not depend on custom forbidden packages " + additionalForbiddenPackages
                            + (allowedAdditionalValueTypes.isEmpty() ? "" : " (excluding whitelisted value types)"));
            customForbiddenRule.check(imported);
        }
    }

    private static ArchCondition<JavaField> beFinalAndImmutableField() {
        return new ArchCondition<>("be final and have an immutable field type") {
            @Override
            public void check(JavaField field, ConditionEvents events) {
                if (!field.getModifiers().contains(JavaModifier.FINAL)) {
                    events.add(SimpleConditionEvent.violated(
                            field,
                            "Field " + field.getFullName() + " is not final"));
                    return;
                }
                JavaClass rawType = field.getRawType();
                String typeName = rawType.getName();
                boolean isStatic = field.getModifiers().contains(JavaModifier.STATIC);

                if (rawType.isArray()) {
                    events.add(SimpleConditionEvent.violated(
                            field,
                            "Field " + field.getFullName() + " has mutable array type " + typeName));
                } else if (typeName.startsWith("java.util.concurrent.atomic.")
                        || isAssignableToType(rawType, ThreadLocal.class)
                        || MUTABLE_CONCRETE_TYPES.contains(typeName)) {
                    events.add(SimpleConditionEvent.violated(
                            field,
                            "Field " + field.getFullName() + " has mutable type " + typeName));
                } else if (!isStatic
                        && (rawType.isAssignableTo(Collection.class) || rawType.isAssignableTo(Map.class))) {
                    events.add(SimpleConditionEvent.violated(
                            field,
                            "Non-static field " + field.getFullName()
                                    + " has Collection/Map type " + typeName));
                }
            }
        };
    }

    private static ArchCondition<JavaClass> notConstructMutableContainersInInitializers() {
        return new ArchCondition<>("not instantiate mutable containers in <init> or <clinit>") {
            @Override
            public void check(JavaClass javaClass, ConditionEvents events) {
                for (JavaConstructorCall call : javaClass.getConstructorCallsFromSelf()) {
                    if (!isInitializer(call.getOrigin())) {
                        continue;
                    }
                    String targetName = call.getTargetOwner().getName();
                    if (MUTABLE_CONCRETE_TYPES.contains(targetName)
                            || targetName.startsWith("java.util.concurrent.atomic.")
                            || isAssignableToType(call.getTargetOwner(), ThreadLocal.class)) {
                        events.add(SimpleConditionEvent.violated(
                                call,
                                "Initializer " + call.getOrigin().getFullName()
                                        + " constructs mutable container " + targetName));
                    }
                }
                for (JavaMethodCall call : javaClass.getMethodCallsFromSelf()) {
                    if (!isInitializer(call.getOrigin())) {
                        continue;
                    }
                    String targetOwner = call.getTargetOwner().getName();
                    if ("java.util.EnumSet".equals(targetOwner)
                            || ("java.util.Arrays".equals(targetOwner) && "asList".equals(call.getName()))) {
                        events.add(SimpleConditionEvent.violated(
                                call,
                                "Initializer " + call.getOrigin().getFullName()
                                        + " creates mutable container via " + targetOwner + "." + call.getName()));
                    }
                }
            }
        };
    }

    private static boolean isInitializer(JavaCodeUnit unit) {
        String name = unit.getName();
        return "<init>".equals(name) || "<clinit>".equals(name);
    }

    private static ArchCondition<JavaClass> notInvokeOrReferenceImpureMethods() {
        return new ArchCondition<>("not call or reference nondeterministic/impure methods or fields") {
            @Override
            public void check(JavaClass javaClass, ConditionEvents events) {
                for (JavaAccess<?> access : javaClass.getAccessesFromSelf()) {
                    if (access instanceof JavaFieldAccess fieldAccess) {
                        String targetOwner = fieldAccess.getTargetOwner().getName();
                        String fieldName = fieldAccess.getName();
                        if (isForbiddenFieldTarget(targetOwner, fieldName)) {
                            String message = String.format(
                                    "Impure field access in %s: %s accesses forbidden %s.%s",
                                    javaClass.getName(),
                                    fieldAccess.getOrigin().getFullName(),
                                    targetOwner,
                                    fieldName);
                            events.add(SimpleConditionEvent.violated(fieldAccess, message));
                        }
                        continue;
                    }
                    if (!(access instanceof JavaCodeUnitAccess<?> codeUnitAccess)) {
                        continue;
                    }
                    JavaClass targetOwnerClass = codeUnitAccess.getTargetOwner();
                    String targetOwner = targetOwnerClass.getName();
                    String targetName = codeUnitAccess.getName();

                    if (isForbiddenTarget(targetOwnerClass, targetOwner, targetName)) {
                        String message = String.format(
                                "Impure access in %s: %s accesses forbidden %s.%s",
                                javaClass.getName(),
                                codeUnitAccess.getOrigin().getFullName(),
                                targetOwner,
                                targetName);
                        events.add(SimpleConditionEvent.violated(codeUnitAccess, message));
                    }
                }
            }
        };
    }

    private static boolean isForbiddenFieldTarget(String ownerClassName, String fieldName) {
        Set<String> bannedFields = FORBIDDEN_EXACT_FIELDS.get(ownerClassName);
        return bannedFields != null && bannedFields.contains(fieldName);
    }

    private static boolean isForbiddenTarget(JavaClass ownerClass, String ownerClassName, String methodName) {
        if (FORBIDDEN_EXACT_CLASSES.contains(ownerClassName)
                || isAssignableToType(ownerClass, ThreadLocal.class)
                || isAssignableToType(ownerClass, Executor.class)
                || isAssignableToType(ownerClass, Thread.class)
                || ownerClassName.startsWith("java.lang.Thread$Builder")
                || ownerClassName.startsWith("java.util.concurrent.atomic.")
                || ownerClassName.startsWith("java.util.concurrent.locks.")
                || ownerClassName.startsWith("java.util.random.")) {
            return true;
        }
        Set<String> bannedMethods = FORBIDDEN_EXACT_METHODS.get(ownerClassName);
        if (bannedMethods != null && bannedMethods.contains(methodName)) {
            return true;
        }
        return "java.time.Clock".equals(ownerClassName) && methodName.startsWith("system");
    }

    private static DescribedPredicate<JavaClass> assignableToResolved(Class<?> target) {
        return new DescribedPredicate<>("be assignable to " + target.getName()) {
            @Override
            public boolean test(JavaClass input) {
                return isAssignableToType(input, target);
            }
        };
    }

    private static boolean isAssignableToType(JavaClass javaClass, Class<?> target) {
        if (javaClass.isAssignableTo(target) || target.getName().equals(javaClass.getName())) {
            return true;
        }
        if (javaClass.isPrimitive() || javaClass.isArray()) {
            return false;
        }
        try {
            Class<?> resolved = Class.forName(javaClass.getName(), false, PurityRules.class.getClassLoader());
            return target.isAssignableFrom(resolved);
        } catch (ClassNotFoundException | LinkageError e) {
            return false;
        }
    }
}
