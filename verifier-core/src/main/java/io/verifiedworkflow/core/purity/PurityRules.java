package io.verifiedworkflow.core.purity;

import static com.tngtech.archunit.core.domain.JavaClass.Predicates.resideInAnyPackage;
import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.classes;
import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.fields;
import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noClasses;

import com.tngtech.archunit.base.DescribedPredicate;
import com.tngtech.archunit.core.domain.JavaAccess;
import com.tngtech.archunit.core.domain.JavaClass;
import com.tngtech.archunit.core.domain.JavaClasses;
import com.tngtech.archunit.core.domain.JavaCodeUnitAccess;
import com.tngtech.archunit.core.domain.JavaModifier;
import com.tngtech.archunit.core.importer.ClassFileImporter;
import com.tngtech.archunit.lang.ArchCondition;
import com.tngtech.archunit.lang.ArchRule;
import com.tngtech.archunit.lang.ConditionEvents;
import com.tngtech.archunit.lang.SimpleConditionEvent;
import io.verifiedworkflow.core.annotation.VerifiedWorkflow;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * ArchUnit architectural purity guard enforcing Blood-inspired pure workflow specifications.
 */
public final class PurityRules {

    private static final String[] FORBIDDEN_PACKAGES = {
        "io.temporal..",
        "java.io..",
        "java.nio.file..",
        "java.net..",
        "java.sql.."
    };

    private static final Set<String> FORBIDDEN_EXACT_CLASSES = Set.of(
            "java.util.Random",
            "java.security.SecureRandom",
            "java.util.Date",
            "java.util.concurrent.ThreadLocalRandom",
            "java.util.concurrent.CompletableFuture");

    private static final Map<String, Set<String>> FORBIDDEN_EXACT_METHODS = Map.ofEntries(
            Map.entry("java.lang.System", Set.of("currentTimeMillis", "nanoTime", "getenv")),
            Map.entry("java.lang.Math", Set.of("random")),
            Map.entry("java.lang.StrictMath", Set.of("random")),
            Map.entry("java.util.UUID", Set.of("randomUUID")),
            Map.entry("java.time.Instant", Set.of("now")),
            Map.entry("java.time.LocalDateTime", Set.of("now")),
            Map.entry("java.time.LocalDate", Set.of("now")),
            Map.entry("java.time.LocalTime", Set.of("now")),
            Map.entry("java.time.ZonedDateTime", Set.of("now")),
            Map.entry("java.time.OffsetDateTime", Set.of("now")),
            Map.entry("java.lang.Thread", Set.of("sleep")));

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

        // Rule 1 (REQ-PURITY-002): No dependencies on base forbidden packages or impure utility classes
        ArchRule forbiddenPackagesAndTypes = noClasses()
                .should().dependOnClassesThat(
                        resideInAnyPackage(FORBIDDEN_PACKAGES)
                                .or(JavaClass.Predicates.equivalentTo(java.util.Random.class))
                                .or(JavaClass.Predicates.equivalentTo(java.security.SecureRandom.class))
                                .or(JavaClass.Predicates.equivalentTo(java.util.Date.class))
                                .or(JavaClass.Predicates.equivalentTo(java.util.concurrent.ThreadLocalRandom.class))
                                .or(JavaClass.Predicates.equivalentTo(java.util.concurrent.CompletableFuture.class)))
                .because("Verified workflow specs in '" + specPackage
                        + "' must remain pure and free of Temporal SDK, I/O, network, SQL, legacy Date, async, and RNG APIs");

        // Rule 2 (REQ-PURITY-003): No nondeterministic or side-effecting method calls or method references
        // (covers regular methods, static initializers, helper classes, lambdas, and method references)
        ArchRule noNondeterministicCalls = classes()
                .should(notInvokeOrReferenceImpureMethods())
                .because("Verified workflow specs in '" + specPackage
                        + "' must not invoke or reference nondeterministic clocks, RNG, env vars, or Thread.sleep");

        // Rule 3 (REQ-PURITY-004): Stateless @VerifiedWorkflow classes (no non-final instance or static fields)
        ArchRule statelessVerifiedWorkflow = fields()
                .that().areDeclaredInClassesThat().areAnnotatedWith(VerifiedWorkflow.class)
                .and().doNotHaveModifier(JavaModifier.SYNTHETIC)
                .should().beFinal()
                .allowEmptyShould(true)
                .because("@VerifiedWorkflow classes must be stateless (no non-final instance or static fields)");

        forbiddenPackagesAndTypes.check(imported);
        noNondeterministicCalls.check(imported);
        statelessVerifiedWorkflow.check(imported);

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

    private static ArchCondition<JavaClass> notInvokeOrReferenceImpureMethods() {
        return new ArchCondition<>("not call or reference nondeterministic/impure methods") {
            @Override
            public void check(JavaClass javaClass, ConditionEvents events) {
                for (JavaAccess<?> access : javaClass.getAccessesFromSelf()) {
                    if (!(access instanceof JavaCodeUnitAccess<?> codeUnitAccess)) {
                        continue;
                    }
                    String targetOwner = codeUnitAccess.getTargetOwner().getName();
                    String targetName = codeUnitAccess.getName();

                    if (isForbiddenTarget(targetOwner, targetName)) {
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

    private static boolean isForbiddenTarget(String ownerClassName, String methodName) {
        if (FORBIDDEN_EXACT_CLASSES.contains(ownerClassName)) {
            return true;
        }
        Set<String> bannedMethods = FORBIDDEN_EXACT_METHODS.get(ownerClassName);
        if (bannedMethods != null && bannedMethods.contains(methodName)) {
            return true;
        }
        return "java.time.Clock".equals(ownerClassName) && methodName.startsWith("system");
    }
}
