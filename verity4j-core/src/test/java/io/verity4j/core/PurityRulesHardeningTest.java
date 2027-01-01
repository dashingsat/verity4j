package io.verity4j.core;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.catchThrowable;

import io.verity4j.core.purity.PurityRules;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * Independent Red-Phase tests for Phase 3 REQ-P3-001:
 * Expanded {@link PurityRules} concurrency, randomness, Thread, and System bans.
 * Every fixture lives in its own isolated package under
 * {@code io.verity4j.core.purity.fixtures.p3_*}.
 */
class PurityRulesHardeningTest {

    private static final String FIXTURES_ROOT = "io.verity4j.core.purity.fixtures.";

    private static void assertRejectedCiting(String fixtureSubpackage, String... expectedAnyOf) {
        String pkg = FIXTURES_ROOT + fixtureSubpackage;
        Throwable thrown = catchThrowable(() -> PurityRules.assertVerifiedWorkflowPurity(pkg));
        assertThat(thrown)
                .as("Expected PurityRules to reject impure fixture package: %s", pkg)
                .isInstanceOf(AssertionError.class);

        String message = thrown.getMessage();
        assertThat(message)
                .as("Anti-vacuous check: failure for %s must be a purity violation, not empty package", pkg)
                .isNotBlank()
                .doesNotContain("No classes found");

        boolean citedExpected = false;
        for (String token : expectedAnyOf) {
            if (message.contains(token)) {
                citedExpected = true;
                break;
            }
        }
        assertThat(citedExpected)
                .as("Expected violation message for %s to cite one of %s, but was:\n%s",
                        pkg, List.of(expectedAnyOf), message)
                .isTrue();
    }

    private static void assertRejectedCitingAll(String fixtureSubpackage, String... expectedAll) {
        String pkg = FIXTURES_ROOT + fixtureSubpackage;
        Throwable thrown = catchThrowable(() -> PurityRules.assertVerifiedWorkflowPurity(pkg));
        assertThat(thrown)
                .as("Expected PurityRules to reject impure fixture package: %s", pkg)
                .isInstanceOf(AssertionError.class);

        String message = thrown.getMessage();
        assertThat(message)
                .as("Anti-vacuous check: failure for %s must be a purity violation, not empty package", pkg)
                .isNotBlank()
                .doesNotContain("No classes found");

        for (String token : expectedAll) {
            assertThat(message)
                    .as("Expected violation message for %s to cite '%s'", pkg, token)
                    .contains(token);
        }
    }

    // -------------------------------------------------------------------------
    // Positive Control (REQ-P3-001)
    // -------------------------------------------------------------------------

    @Test
    void reqP3001_cleanControlWithPureRecordInstantValueAndSystemArraycopyPasses() {
        assertThatCode(() -> PurityRules.assertVerifiedWorkflowPurity(FIXTURES_ROOT + "p3_clean_control"))
                .as("Pure record compact ctor, Instant value operations, and System.arraycopy must pass PurityRules")
                .doesNotThrowAnyException();
    }

    // -------------------------------------------------------------------------
    // Randomness APIs: SplittableRandom & java.util.random.. (REQ-P3-001)
    // -------------------------------------------------------------------------

    @Test
    void reqP3001_rejectsSplittableRandomAndJavaUtilRandomPackage() {
        assertRejectedCiting("p3_splittable_random", "SplittableRandom");
        assertRejectedCiting("p3_random_generator", "RandomGenerator", "java.util.random");
        assertRejectedCiting("p3_random_generator_factory", "RandomGeneratorFactory", "java.util.random");
    }

    // -------------------------------------------------------------------------
    // Locks: java.util.concurrent.locks.. (REQ-P3-001)
    // -------------------------------------------------------------------------

    @Test
    void reqP3001_rejectsJavaUtilConcurrentLocksPackage() {
        assertRejectedCiting("p3_reentrant_lock", "ReentrantLock", "java.util.concurrent.locks");
        assertRejectedCiting("p3_reentrant_read_write_lock", "ReentrantReadWriteLock", "java.util.concurrent.locks");
        assertRejectedCiting("p3_stamped_lock", "StampedLock", "java.util.concurrent.locks");
        assertRejectedCiting("p3_lock_support", "LockSupport", "java.util.concurrent.locks");
    }

    // -------------------------------------------------------------------------
    // Executors & Executor subtypes (REQ-P3-001)
    // -------------------------------------------------------------------------

    @Test
    void reqP3001_rejectsExecutorsAndAnyExecutorSubtype() {
        assertRejectedCiting("p3_executors", "Executors", "Executor");
        assertRejectedCiting("p3_executor_service", "ExecutorService", "Executor");
        assertRejectedCiting("p3_scheduled_executor_service", "ScheduledExecutorService", "Executor");
        assertRejectedCiting("p3_thread_pool_executor", "ThreadPoolExecutor", "Executor");
        assertRejectedCiting("p3_fork_join_pool", "ForkJoinPool", "Executor");
        assertRejectedCiting("p3_custom_executor", "DirectExecutor", "Executor");
    }

    // -------------------------------------------------------------------------
    // Thread constructors, subclasses, Builder, and lifecycle/virtual methods (REQ-P3-001)
    // -------------------------------------------------------------------------

    @Test
    void reqP3001_rejectsThreadConstructorsSubclassesBuildersAndMethods() {
        assertRejectedCiting("p3_thread_new", "java.lang.Thread");
        assertRejectedCiting("p3_thread_subclass", "java.lang.Thread", "CustomWorkerThread");
        assertRejectedCiting("p3_thread_builder", "java.lang.Thread$Builder", "java.lang.Thread");
        assertRejectedCiting("p3_thread_start", "java.lang.Thread");
        assertRejectedCiting("p3_thread_start_virtual", "java.lang.Thread");
        assertRejectedCiting("p3_thread_of_virtual", "java.lang.Thread");
        assertRejectedCiting("p3_thread_of_platform", "java.lang.Thread");
        assertRejectedCiting("p3_thread_current", "java.lang.Thread");
        assertRejectedCiting("p3_thread_yield", "java.lang.Thread");
    }

    // -------------------------------------------------------------------------
    // System methods (REQ-P3-001)
    // -------------------------------------------------------------------------

    @Test
    void reqP3001_rejectsImpureSystemMethods() {
        assertRejectedCitingAll("p3_system_get_property", "java.lang.System", "getProperty");
        assertRejectedCitingAll("p3_system_set_property", "java.lang.System", "setProperty");
        assertRejectedCitingAll("p3_system_clear_property", "java.lang.System", "clearProperty");
        assertRejectedCitingAll("p3_system_exit", "java.lang.System", "exit");
        assertRejectedCitingAll("p3_system_identity_hash_code", "java.lang.System", "identityHashCode");
    }

    // -------------------------------------------------------------------------
    // System.out / System.err / System.in field accesses, method refs, lambdas (REQ-P3-001)
    // -------------------------------------------------------------------------

    @Test
    void reqP3001_rejectsSystemStandardStreamFieldAccessesMethodRefsAndLambdas() {
        assertRejectedCiting("p3_system_out", "java.lang.System.out", "java.io.PrintStream");
        assertRejectedCiting("p3_system_out_field_read", "java.lang.System.out", "java.io.PrintStream");
        assertRejectedCiting("p3_system_err", "java.lang.System.err", "java.io.PrintStream");
        assertRejectedCiting("p3_system_err_field_read", "java.lang.System.err", "java.io.PrintStream");
        assertRejectedCiting("p3_system_in", "java.lang.System.in", "java.io.InputStream");
        assertRejectedCiting("p3_system_out_method_ref", "java.lang.System.out", "java.io.PrintStream");
        assertRejectedCiting("p3_system_out_lambda", "java.lang.System.out", "java.io.PrintStream");
    }

    // -------------------------------------------------------------------------
    // Record compact constructors accessing impure APIs (REQ-P3-001)
    // -------------------------------------------------------------------------

    @Test
    void reqP3001_rejectsImpureCallsInsideRecordCompactConstructors() {
        assertRejectedCitingAll("p3_record_compact_ctor_system_prop", "java.lang.System", "getProperty");
        assertRejectedCitingAll("p3_record_compact_ctor_instant_now", "java.time.Instant", "now");
    }
}
