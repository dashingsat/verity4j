package io.verity4j.core;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.catchThrowable;

import io.verity4j.core.annotation.Action;
import io.verity4j.core.annotation.InitialState;
import io.verity4j.core.annotation.VerifiedWorkflow;
import io.verity4j.core.effect.Effect;
import io.verity4j.core.effect.StepResult;
import io.verity4j.core.engine.JavaModelChecker;
import io.verity4j.core.engine.VerificationOptions;
import io.verity4j.core.engine.VerificationReport;
import io.verity4j.core.property.PropertyExplorer;
import io.verity4j.core.property.PropertyOptions;
import io.verity4j.core.property.PropertyReport;
import java.math.BigDecimal;
import java.math.BigInteger;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.MonthDay;
import java.time.OffsetDateTime;
import java.time.OffsetTime;
import java.time.Period;
import java.time.Year;
import java.time.YearMonth;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.BitSet;
import java.util.Collections;
import java.util.Date;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;

/**
 * Independent Red-Phase tests for Phase 3 REQ-P3-002, REQ-P3-003, and REQ-P3-004:
 * Allowlist-based {@code StateImmutabilityValidator}, {@code withAllowedValueTypes(...)},
 * rejection of mutable containers/wrapper traps/custom POJOs, and actionable root-qualified
 * error diagnostics across both {@link JavaModelChecker} and {@link PropertyExplorer}.
 */
class StateImmutabilityAllowlistTest {

    // =========================================================================
    // Shared Domain Fixtures
    // =========================================================================

    enum SimpleMode {
        IDLE,
        DONE
    }

    /** Constant-body enum whose runtime class is an anonymous subclass (cls.isEnum() == false). */
    enum ConstantBodyOp {
        ADD {
            @Override
            int apply(int a, int b) {
                return a + b;
            }
        },
        SUB {
            @Override
            int apply(int a, int b) {
                return a - b;
            }
        };

        abstract int apply(int a, int b);
    }

    /** Non-final custom immutable value object (not a Java record) to test exact-class whitelisting. */
    static class MoneyValue {
        private final long cents;
        private final String currency;

        MoneyValue(long cents, String currency) {
            this.cents = cents;
            this.currency = Objects.requireNonNull(currency);
        }

        long cents() {
            return cents;
        }

        String currency() {
            return currency;
        }

        @Override
        public boolean equals(Object o) {
            if (this == o) {
                return true;
            }
            if (o == null || getClass() != o.getClass()) {
                return false;
            }
            MoneyValue that = (MoneyValue) o;
            return cents == that.cents && currency.equals(that.currency);
        }

        @Override
        public int hashCode() {
            return Objects.hash(cents, currency);
        }

        @Override
        public String toString() {
            return currency + ":" + cents;
        }
    }

    /** Adversarial mutable subclass of MoneyValue — must NOT piggyback on MoneyValue.class whitelist. */
    static class EvilMoney extends MoneyValue {
        int mutableSecret;

        EvilMoney(long cents, String currency, int mutableSecret) {
            super(cents, currency);
            this.mutableSecret = mutableSecret;
        }
    }

    /** Adversarial mutable subclass of BigDecimal. */
    static class MutableBigDecimal extends BigDecimal {
        int mutableTag;

        MutableBigDecimal(String val, int mutableTag) {
            super(val);
            this.mutableTag = mutableTag;
        }
    }

    /** Adversarial mutable subclass of BigInteger. */
    static class MutableBigInteger extends BigInteger {
        int mutableTag;

        MutableBigInteger(String val, int mutableTag) {
            super(val);
            this.mutableTag = mutableTag;
        }
    }

    /** Arbitrary non-record mutable POJO. */
    static class MutableBox {
        int x;

        MutableBox(int x) {
            this.x = x;
        }
    }

    /** Self-referential cyclic mutable POJO. */
    static class CyclicNode {
        CyclicNode self;
    }

    // =========================================================================
    // Helper: Generic Single-State & Two-Step Specs
    // =========================================================================

    record BoxState(int step, Object payload) {}

    @VerifiedWorkflow
    static class InitialPayloadSpec {
        private final Object payload;

        InitialPayloadSpec(Object payload) {
            this.payload = payload;
        }

        @InitialState
        public BoxState initial() {
            return new BoxState(0, payload);
        }

        @Action(name = "noop")
        public StepResult<BoxState, Effect> noop(BoxState s) {
            return StepResult.disabled();
        }
    }

    @VerifiedWorkflow
    static class TransitionPayloadSpec {
        private final Object transitionPayload;

        TransitionPayloadSpec(Object transitionPayload) {
            this.transitionPayload = transitionPayload;
        }

        @InitialState
        public BoxState initial() {
            return new BoxState(0, "clean-init");
        }

        @Action(name = "advance")
        public StepResult<BoxState, Effect> advance(BoxState s) {
            return s.step() == 0
                    ? StepResult.of(new BoxState(1, transitionPayload), "advanced")
                    : StepResult.disabled();
        }
    }

    private static void assertRejectedInBothEngines(String label, Object spec) {
        PropertyOptions propOpts = new PropertyOptions(10, 5, 42L, false, 0);

        assertThatThrownBy(() -> JavaModelChecker.verify(spec, VerificationOptions.defaults().withWorkers(1)))
                .as("[%s] JavaModelChecker (serial) must reject with IllegalStateException", label)
                .isInstanceOf(IllegalStateException.class);

        assertThatThrownBy(() -> JavaModelChecker.verify(spec, VerificationOptions.defaults().withWorkers(4)))
                .as("[%s] JavaModelChecker (parallel) must reject with IllegalStateException", label)
                .isInstanceOf(IllegalStateException.class);

        assertThatThrownBy(() -> PropertyExplorer.explore(spec, propOpts))
                .as("[%s] PropertyExplorer must reject with IllegalStateException", label)
                .isInstanceOf(IllegalStateException.class);
    }

    // =========================================================================
    // REQ-P3-002: Positive Allowlist Coverage
    // =========================================================================

    record PrimitivesAndWrappers(
            boolean pBool,
            byte pByte,
            short pShort,
            char pChar,
            int pInt,
            long pLong,
            float pFloat,
            double pDouble,
            Boolean wBool,
            Byte wByte,
            Short wShort,
            Character wChar,
            Integer wInt,
            Long wLong,
            Float wFloat,
            Double wDouble,
            String nullableText) {}

    record JavaTimeValues(
            Instant instant,
            LocalDate localDate,
            LocalTime localTime,
            LocalDateTime localDateTime,
            ZonedDateTime zonedDateTime,
            OffsetDateTime offsetDateTime,
            OffsetTime offsetTime,
            Duration duration,
            Period period,
            ZoneId zoneRegion,
            ZoneOffset zoneOffset,
            Year year,
            YearMonth yearMonth,
            MonthDay monthDay) {}

    record ImmutableCollections(
            List<Integer> list0,
            List<Integer> list1,
            List<Integer> list2,
            List<Integer> listN,
            List<String> listCopyOf,
            List<Integer> subList,
            Set<Integer> set0,
            Set<Integer> set1,
            Set<Integer> setN,
            Set<String> setCopyOf,
            Map<String, Integer> map0,
            Map<String, Integer> map1,
            Map<String, Integer> mapN,
            Map<String, Integer> mapEntries,
            Map<String, Integer> mapCopyOf,
            List<String> emptyList,
            Set<String> emptySet,
            Map<String, String> emptyMap,
            List<String> singletonList,
            Set<String> singletonSet,
            Map<String, Integer> singletonMap) {}

    record FullAllowlistState(
            int step,
            PrimitivesAndWrappers primitives,
            String text,
            SimpleMode simpleMode,
            ConstantBodyOp constantBodyEnum,
            BigDecimal decimal,
            BigInteger bigInt,
            UUID uuid,
            JavaTimeValues timeValues,
            Optional<PrimitivesAndWrappers> presentOpt,
            Optional<String> emptyOpt,
            ImmutableCollections collections) {}

    @VerifiedWorkflow(name = "FullAllowlistSpec")
    static class FullAllowlistSpec {

        private static FullAllowlistState stateForStep(int step) {
            PrimitivesAndWrappers paw = new PrimitivesAndWrappers(
                    step > 0,
                    (byte) 1,
                    (short) 2,
                    'A',
                    step,
                    100L + step,
                    1.5f,
                    2.5d,
                    Boolean.TRUE,
                    Byte.valueOf((byte) 3),
                    Short.valueOf((short) 4),
                    Character.valueOf('Z'),
                    Integer.valueOf(step),
                    Long.valueOf(200L),
                    Float.valueOf(3.5f),
                    Double.valueOf(4.5d),
                    null);

            ZoneId nyZone = ZoneId.of("America/New_York"); // java.time.ZoneRegion
            JavaTimeValues jtv = new JavaTimeValues(
                    Instant.EPOCH.plusSeconds(step),
                    LocalDate.of(2026, 1, 15),
                    LocalTime.of(12, 30, 45),
                    LocalDateTime.of(2026, 1, 15, 12, 30, 45),
                    ZonedDateTime.of(2026, 1, 15, 12, 30, 45, 0, nyZone),
                    OffsetDateTime.of(2026, 1, 15, 12, 30, 45, 0, ZoneOffset.UTC),
                    OffsetTime.of(12, 30, 45, 0, ZoneOffset.UTC),
                    Duration.ofSeconds(30),
                    Period.ofDays(7),
                    nyZone,
                    ZoneOffset.UTC,
                    Year.of(2026),
                    YearMonth.of(2026, 1),
                    MonthDay.of(1, 15));

            ImmutableCollections cols = new ImmutableCollections(
                    List.of(),
                    List.of(1),
                    List.of(1, 2),
                    List.of(1, 2, 3),
                    List.copyOf(new ArrayList<>(List.of("a", "b"))),
                    List.of(1, 2, 3).subList(0, 2),
                    Set.of(),
                    Set.of(1),
                    Set.of(1, 2, 3),
                    Set.copyOf(new HashSet<>(List.of("x", "y"))),
                    Map.of(),
                    Map.of("a", 1),
                    Map.of("a", 1, "b", 2),
                    Map.ofEntries(Map.entry("k1", 1), Map.entry("k2", 2), Map.entry("k3", 3)),
                    Map.copyOf(new HashMap<>(Map.of("p", 10))),
                    Collections.emptyList(),
                    Collections.emptySet(),
                    Collections.emptyMap(),
                    Collections.singletonList("only"),
                    Collections.singleton("only"),
                    Collections.singletonMap("onlyKey", 1));

            return new FullAllowlistState(
                    step,
                    paw,
                    "step-" + step,
                    step == 0 ? SimpleMode.IDLE : SimpleMode.DONE,
                    step == 0 ? ConstantBodyOp.ADD : ConstantBodyOp.SUB,
                    new BigDecimal("12.34"),
                    BigInteger.valueOf(9876543210L),
                    UUID.fromString("00000000-0000-0000-0000-000000000001"),
                    jtv,
                    Optional.of(paw),
                    Optional.empty(),
                    cols);
        }

        @InitialState
        public FullAllowlistState initial() {
            return stateForStep(0);
        }

        @Action(name = "finish")
        public StepResult<FullAllowlistState, Effect> finish(FullAllowlistState s) {
            return s.step() == 0
                    ? StepResult.of(stateForStep(1), "finished")
                    : StepResult.disabled();
        }
    }

    @Test
    void reqP3002_fullAllowlistStateRecordPassesModelCheckerAndPropertyExplorer() {
        FullAllowlistSpec spec = new FullAllowlistSpec();

        // Sanity check that our fixture truly exercises constant-body enum subclass & ZoneRegion & SubList
        assertThat(ConstantBodyOp.ADD.getClass().isEnum()).isFalse();
        assertThat(ZoneId.of("America/New_York").getClass().getName()).isEqualTo("java.time.ZoneRegion");
        assertThat(List.of(1, 2, 3).subList(0, 2).getClass().getName()).contains("SubList");

        VerificationReport<FullAllowlistState> serial =
                JavaModelChecker.verify(spec, VerificationOptions.defaults().withWorkers(1));
        assertThat(serial.passed()).isTrue();
        assertThat(serial.distinctStates()).isEqualTo(2);

        VerificationReport<FullAllowlistState> parallel =
                JavaModelChecker.verify(spec, VerificationOptions.defaults().withWorkers(4));
        assertThat(parallel.passed()).isTrue();
        assertThat(parallel.distinctStates()).isEqualTo(2);

        PropertyReport<FullAllowlistState> prop =
                PropertyExplorer.explore(spec, PropertyOptions.defaults().withTrials(10).withMaxStepsPerTrial(5));
        assertThat(prop.passed()).isTrue();
    }

    // =========================================================================
    // REQ-P3-002: withAllowedValueTypes(...) Positive & Chaining & Backward Compatibility
    // =========================================================================

    record MoneyState(
            int step,
            MoneyValue balance,
            List<MoneyValue> history,
            Optional<MoneyValue> pending,
            Map<String, MoneyValue> buckets) {}

    @VerifiedWorkflow(name = "MoneyWorkflow")
    static class MoneyWorkflowSpec {
        @InitialState
        public MoneyState initial() {
            MoneyValue init = new MoneyValue(100, "USD");
            return new MoneyState(0, init, List.of(init), Optional.empty(), Map.of("main", init));
        }

        @Action(name = "credit")
        public StepResult<MoneyState, Effect> credit(MoneyState s) {
            if (s.step() >= 1) {
                return StepResult.disabled();
            }
            MoneyValue updated = new MoneyValue(250, "USD");
            return StepResult.of(
                    new MoneyState(1, updated, List.of(s.balance(), updated), Optional.of(updated), Map.of("main", updated)),
                    "credited");
        }
    }

    @Test
    void reqP3002_withAllowedValueTypesPermitsWhitelistedCustomClassInBothEngines() {
        MoneyWorkflowSpec spec = new MoneyWorkflowSpec();

        // Anti-vacuous control: WITHOUT whitelist, MoneyValue MUST be rejected in both engines
        assertRejectedInBothEngines("MoneyWorkflowWithoutWhitelist", spec);

        // WITH whitelist in VerificationOptions (including chaining before and after other with* methods)
        VerificationOptions vOpts1 = VerificationOptions.defaults()
                .withAllowedValueTypes(MoneyValue.class)
                .withMaxStates(50)
                .withWorkers(1);
        VerificationReport<MoneyState> r1 = JavaModelChecker.verify(spec, vOpts1);
        assertThat(r1.passed()).isTrue();
        assertThat(r1.distinctStates()).isEqualTo(2);

        VerificationOptions vOpts2 = VerificationOptions.defaults()
                .withWorkers(2)
                .withAllowedValueTypes(MoneyValue.class)
                .withCheckIdempotence(true)
                .withCheckLiveness(true);
        VerificationReport<MoneyState> r2 = JavaModelChecker.verify(spec, vOpts2);
        assertThat(r2.passed()).isTrue();
        assertThat(r2.distinctStates()).isEqualTo(2);

        // WITH whitelist in PropertyOptions (including chaining before and after other with* methods)
        PropertyOptions pOpts1 = PropertyOptions.defaults()
                .withAllowedValueTypes(MoneyValue.class)
                .withTrials(10)
                .withMaxStepsPerTrial(5);
        PropertyReport<MoneyState> pr1 = PropertyExplorer.explore(spec, pOpts1);
        assertThat(pr1.passed()).isTrue();

        PropertyOptions pOpts2 = PropertyOptions.defaults()
                .withTrials(10)
                .withMaxStepsPerTrial(5)
                .withAllowedValueTypes(MoneyValue.class)
                .withSeed(99L);
        PropertyReport<MoneyState> pr2 = PropertyExplorer.explore(spec, pOpts2);
        assertThat(pr2.passed()).isTrue();

        // Post-action transition introducing whitelisted MoneyValue also passes
        TransitionPayloadSpec transitionSpec = new TransitionPayloadSpec(new MoneyValue(500, "EUR"));
        assertThat(JavaModelChecker.verify(
                        transitionSpec,
                        VerificationOptions.defaults().withAllowedValueTypes(MoneyValue.class))
                .passed())
                .isTrue();
        assertThat(PropertyExplorer.explore(
                        transitionSpec,
                        PropertyOptions.defaults().withTrials(10).withMaxStepsPerTrial(5).withAllowedValueTypes(MoneyValue.class))
                .passed())
                .isTrue();
    }

    @Test
    void reqP3002_backwardCompatibleConstructorsStillCompileAndWork() {
        VerificationOptions threeArg = new VerificationOptions(100, true, true);
        VerificationOptions sixArg = new VerificationOptions(100, true, true, false, false, 1);
        PropertyOptions fiveArg = new PropertyOptions(10, 5, 42L, true, 100);

        FullAllowlistSpec spec = new FullAllowlistSpec();
        assertThat(JavaModelChecker.verify(spec, threeArg).passed()).isTrue();
        assertThat(JavaModelChecker.verify(spec, sixArg).passed()).isTrue();
        assertThat(PropertyExplorer.explore(spec, fiveArg).passed()).isTrue();
    }

    @Test
    void reqP3002_withAllowedValueTypesRejectsInvalidArguments() {
        List<Class<?>> forbiddenWhitelistArgs = List.of(
                String[].class,
                int[].class,
                ArrayList.class,
                HashMap.class,
                HashSet.class,
                StringBuilder.class,
                StringBuffer.class,
                BitSet.class,
                Date.class);

        // VerificationOptions null array & null element
        assertThatThrownBy(() -> VerificationOptions.defaults().withAllowedValueTypes((Class<?>[]) null))
                .as("VerificationOptions.withAllowedValueTypes(null) must throw IllegalArgumentException")
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> VerificationOptions.defaults().withAllowedValueTypes(MoneyValue.class, null))
                .as("VerificationOptions.withAllowedValueTypes containing null must throw IllegalArgumentException")
                .isInstanceOf(IllegalArgumentException.class);

        // PropertyOptions null array & null element
        assertThatThrownBy(() -> PropertyOptions.defaults().withAllowedValueTypes((Class<?>[]) null))
                .as("PropertyOptions.withAllowedValueTypes(null) must throw IllegalArgumentException")
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> PropertyOptions.defaults().withAllowedValueTypes(MoneyValue.class, null))
                .as("PropertyOptions.withAllowedValueTypes containing null must throw IllegalArgumentException")
                .isInstanceOf(IllegalArgumentException.class);

        for (Class<?> badType : forbiddenWhitelistArgs) {
            assertThatThrownBy(() -> VerificationOptions.defaults().withAllowedValueTypes(badType))
                    .as("VerificationOptions.withAllowedValueTypes(%s) must throw IllegalArgumentException", badType.getName())
                    .isInstanceOf(IllegalArgumentException.class);
            assertThatThrownBy(() -> PropertyOptions.defaults().withAllowedValueTypes(badType))
                    .as("PropertyOptions.withAllowedValueTypes(%s) must throw IllegalArgumentException", badType.getName())
                    .isInstanceOf(IllegalArgumentException.class);
        }
    }

    // =========================================================================
    // REQ-P3-002 & REQ-P3-003: Exact-Class Equality & Non-Record Top-Level State
    // =========================================================================

    @Test
    void reqP3002_rejectsMutableSubclassesOfBigDecimalBigIntegerAndWhitelistedValueType() {
        assertRejectedInBothEngines("MutableBigDecimal", new InitialPayloadSpec(new MutableBigDecimal("1.23", 7)));
        assertRejectedInBothEngines("MutableBigInteger", new InitialPayloadSpec(new MutableBigInteger("12345", 9)));

        // EvilMoney extends MoneyValue must be rejected EVEN when MoneyValue.class is whitelisted!
        InitialPayloadSpec evilInitial = new InitialPayloadSpec(new EvilMoney(100, "USD", 42));
        TransitionPayloadSpec evilTransition = new TransitionPayloadSpec(new EvilMoney(200, "USD", 99));

        VerificationOptions vOpts = VerificationOptions.defaults().withAllowedValueTypes(MoneyValue.class);
        PropertyOptions pOpts = PropertyOptions.defaults()
                .withTrials(10)
                .withMaxStepsPerTrial(5)
                .withAllowedValueTypes(MoneyValue.class);

        assertThatThrownBy(() -> JavaModelChecker.verify(evilInitial, vOpts))
                .as("Subclass EvilMoney must be rejected even when MoneyValue is whitelisted (initial, ModelChecker)")
                .isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> PropertyExplorer.explore(evilInitial, pOpts))
                .as("Subclass EvilMoney must be rejected even when MoneyValue is whitelisted (initial, PropertyExplorer)")
                .isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> JavaModelChecker.verify(evilTransition, vOpts))
                .as("Subclass EvilMoney must be rejected even when MoneyValue is whitelisted (transition, ModelChecker)")
                .isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> PropertyExplorer.explore(evilTransition, pOpts))
                .as("Subclass EvilMoney must be rejected even when MoneyValue is whitelisted (transition, PropertyExplorer)")
                .isInstanceOf(IllegalStateException.class);
    }

    @VerifiedWorkflow
    static class NonRecordTopLevelStateSpec {
        @InitialState
        public MoneyValue initial() {
            return new MoneyValue(10, "USD");
        }

        @Action(name = "noop")
        public StepResult<MoneyValue, Effect> noop(MoneyValue s) {
            return StepResult.disabled();
        }
    }

    @Test
    void reqP3003_topLevelStateMustRemainJavaRecordEvenWhenWhitelisted() {
        NonRecordTopLevelStateSpec spec = new NonRecordTopLevelStateSpec();
        VerificationOptions vOpts = VerificationOptions.defaults().withAllowedValueTypes(MoneyValue.class);
        PropertyOptions pOpts = PropertyOptions.defaults()
                .withTrials(10)
                .withMaxStepsPerTrial(5)
                .withAllowedValueTypes(MoneyValue.class);

        assertThatThrownBy(() -> JavaModelChecker.verify(spec, vOpts))
                .as("Top-level workflow state must still be a Java record even if class is whitelisted (ModelChecker)")
                .isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> PropertyExplorer.explore(spec, pOpts))
                .as("Top-level workflow state must still be a Java record even if class is whitelisted (PropertyExplorer)")
                .isInstanceOf(IllegalStateException.class);
    }

    // =========================================================================
    // REQ-P3-003: Reject Arrays, Mutable Containers/Builders, Wrapper Traps, Custom POJOs
    // =========================================================================

    record NullStringArrayState(String[] tags) {}

    record NullIntArrayState(int[] counts) {}

    @VerifiedWorkflow
    static class NullStringArraySpec {
        @InitialState
        public NullStringArrayState initial() {
            return new NullStringArrayState(null);
        }

        @Action(name = "noop")
        public StepResult<NullStringArrayState, Effect> noop(NullStringArrayState s) {
            return StepResult.disabled();
        }
    }

    @VerifiedWorkflow
    static class NullIntArraySpec {
        @InitialState
        public NullIntArrayState initial() {
            return new NullIntArrayState(null);
        }

        @Action(name = "noop")
        public StepResult<NullIntArrayState, Effect> noop(NullIntArrayState s) {
            return StepResult.disabled();
        }
    }

    @Test
    void reqP3003_rejectsArraysIncludingNullValuedDeclaredArrayComponents() {
        assertRejectedInBothEngines("NonNullIntArray", new InitialPayloadSpec(new int[] {1, 2, 3}));
        assertRejectedInBothEngines("NonNullStringArray", new InitialPayloadSpec(new String[] {"a", "b"}));
        assertRejectedInBothEngines("NullDeclaredStringArray", new NullStringArraySpec());
        assertRejectedInBothEngines("NullDeclaredIntArray", new NullIntArraySpec());
    }

    @Test
    void reqP3003_rejectsMutableJdkContainersBuildersDateAndAtomics() {
        assertRejectedInBothEngines("StringBuilder", new InitialPayloadSpec(new StringBuilder("abc")));
        assertRejectedInBothEngines("StringBuffer", new InitialPayloadSpec(new StringBuffer("abc")));
        assertRejectedInBothEngines("JavaUtilDate", new InitialPayloadSpec(new Date(0L)));
        assertRejectedInBothEngines("AtomicInteger", new InitialPayloadSpec(new AtomicInteger(1)));
        assertRejectedInBothEngines("AtomicReference", new InitialPayloadSpec(new AtomicReference<>("x")));
        assertRejectedInBothEngines("ArrayList", new InitialPayloadSpec(new ArrayList<>(List.of("a"))));
        assertRejectedInBothEngines("HashMap", new InitialPayloadSpec(new HashMap<>(Map.of("k", 1))));
        assertRejectedInBothEngines("BitSet", new InitialPayloadSpec(new BitSet()));
        assertRejectedInBothEngines("EnumSet", new InitialPayloadSpec(EnumSet.of(SimpleMode.IDLE)));
        assertRejectedInBothEngines("ArraysAsList", new InitialPayloadSpec(Arrays.asList("a", "b")));
    }

    @Test
    void reqP3003_rejectsUnmodifiableSynchronizedAndCheckedCollectionWrappers() {
        assertRejectedInBothEngines(
                "UnmodifiableListOverArrayList",
                new InitialPayloadSpec(Collections.unmodifiableList(new ArrayList<>(List.of("a")))));
        assertRejectedInBothEngines(
                "UnmodifiableListOverImmutable",
                new InitialPayloadSpec(Collections.unmodifiableList(List.of("a"))));
        assertRejectedInBothEngines(
                "UnmodifiableSet",
                new InitialPayloadSpec(Collections.unmodifiableSet(new HashSet<>(Set.of("a")))));
        assertRejectedInBothEngines(
                "UnmodifiableMap",
                new InitialPayloadSpec(Collections.unmodifiableMap(new HashMap<>(Map.of("a", 1)))));
        assertRejectedInBothEngines(
                "SynchronizedList",
                new InitialPayloadSpec(Collections.synchronizedList(new ArrayList<>(List.of("a")))));
        assertRejectedInBothEngines(
                "SynchronizedSet",
                new InitialPayloadSpec(Collections.synchronizedSet(new HashSet<>(Set.of("a")))));
        assertRejectedInBothEngines(
                "SynchronizedMap",
                new InitialPayloadSpec(Collections.synchronizedMap(new HashMap<>(Map.of("a", 1)))));
        assertRejectedInBothEngines(
                "CheckedList",
                new InitialPayloadSpec(Collections.checkedList(new ArrayList<>(List.of("a")), String.class)));
        assertRejectedInBothEngines(
                "CheckedSet",
                new InitialPayloadSpec(Collections.checkedSet(new HashSet<>(Set.of("a")), String.class)));
        assertRejectedInBothEngines(
                "CheckedMap",
                new InitialPayloadSpec(
                        Collections.checkedMap(new HashMap<>(Map.of("a", 1)), String.class, Integer.class)));
    }

    @Test
    void reqP3003_rejectsCustomMutablePojoDirectNestedCyclicAndPostActionTransition() {
        assertRejectedInBothEngines("DirectMutableBox", new InitialPayloadSpec(new MutableBox(1)));
        assertRejectedInBothEngines("ListOfMutableBox", new InitialPayloadSpec(List.of(new MutableBox(1))));
        assertRejectedInBothEngines("SetOfMutableBox", new InitialPayloadSpec(Set.of(new MutableBox(1))));
        assertRejectedInBothEngines("MapKeyMutableBox", new InitialPayloadSpec(Map.of(new MutableBox(1), "v")));
        assertRejectedInBothEngines("MapValueMutableBox", new InitialPayloadSpec(Map.of("k", new MutableBox(1))));
        assertRejectedInBothEngines("OptionalOfMutableBox", new InitialPayloadSpec(Optional.of(new MutableBox(1))));

        // Cyclic mutable POJO must fail cleanly with IllegalStateException (not StackOverflowError)
        CyclicNode cyclic = new CyclicNode();
        cyclic.self = cyclic;
        assertRejectedInBothEngines("CyclicMutablePojo", new InitialPayloadSpec(cyclic));

        // Post-action transition introducing mutable POJO or wrapper trap must be caught in both engines
        assertRejectedInBothEngines("PostActionMutableBox", new TransitionPayloadSpec(new MutableBox(2)));
        assertRejectedInBothEngines(
                "PostActionUnmodifiableList",
                new TransitionPayloadSpec(Collections.unmodifiableList(new ArrayList<>(List.of("x")))));
        assertRejectedInBothEngines("PostActionStringBuilder", new TransitionPayloadSpec(new StringBuilder("mut")));
    }

    // =========================================================================
    // REQ-P3-004: Clear Actionable Root-Qualified Error Messages
    // =========================================================================

    record Metadata(MutableBox box) {}

    record ApprovalState(Metadata metadata) {}

    @VerifiedWorkflow
    static class ApprovalNestedSpec {
        @InitialState
        public ApprovalState initial() {
            return new ApprovalState(new Metadata(new MutableBox(42)));
        }

        @Action(name = "noop")
        public StepResult<ApprovalState, Effect> noop(ApprovalState s) {
            return StepResult.disabled();
        }
    }

    record RootState(List<Object> items) {}

    @VerifiedWorkflow
    static class RootListSpec {
        @InitialState
        public RootState initial() {
            return new RootState(List.of(new MutableBox(7)));
        }

        @Action(name = "noop")
        public StepResult<RootState, Effect> noop(RootState s) {
            return StepResult.disabled();
        }
    }

    record OptHolder(Optional<Object> opt) {}

    record Mid(Map<String, OptHolder> map) {}

    record Root(List<Mid> mid) {}

    @VerifiedWorkflow
    static class DeepPathSpec {
        @InitialState
        public Root initial() {
            return new Root(List.of(new Mid(Map.of("k", new OptHolder(Optional.of(new MutableBox(99)))))));
        }

        @Action(name = "noop")
        public StepResult<Root, Effect> noop(Root s) {
            return StepResult.disabled();
        }
    }

    record WrapperState(List<String> items) {}

    @VerifiedWorkflow
    static class WrapperDiagnosticSpec {
        private final List<String> wrapper;

        WrapperDiagnosticSpec(List<String> wrapper) {
            this.wrapper = wrapper;
        }

        @InitialState
        public WrapperState initial() {
            return new WrapperState(wrapper);
        }

        @Action(name = "noop")
        public StepResult<WrapperState, Effect> noop(WrapperState s) {
            return StepResult.disabled();
        }
    }

    private static void assertActionableAllowlistError(
            Throwable thrown, String expectedRootPath, Class<?> expectedConcreteClass) {
        assertThat(thrown).isInstanceOf(IllegalStateException.class);
        String msg = thrown.getMessage();
        assertThat(msg)
                .as("Error message must include root-qualified path '%s' without double/leading dots", expectedRootPath)
                .isNotBlank()
                .contains(expectedRootPath)
                .doesNotContain("..")
                .doesNotContain("'." )
                .contains(expectedConcreteClass.getName())
                .contains("record")
                .contains("List.of")
                .contains("Set.of")
                .contains("Map.of")
                .contains("copyOf")
                .contains("withAllowedValueTypes");
    }

    @Test
    void reqP3004_nestedRecordErrorMessageIncludesRootQualifiedPathClassAndGuidance() {
        ApprovalNestedSpec spec = new ApprovalNestedSpec();

        Throwable mcThrown = catchThrowable(() -> JavaModelChecker.verify(spec));
        assertActionableAllowlistError(mcThrown, "ApprovalState.metadata.box", MutableBox.class);

        Throwable peThrown = catchThrowable(() -> PropertyExplorer.explore(spec));
        assertActionableAllowlistError(peThrown, "ApprovalState.metadata.box", MutableBox.class);
    }

    @Test
    void reqP3004_listElementErrorMessageIncludesRootQualifiedPathClassAndGuidance() {
        RootListSpec spec = new RootListSpec();

        Throwable mcThrown = catchThrowable(() -> JavaModelChecker.verify(spec));
        assertActionableAllowlistError(mcThrown, "RootState.items[0]", MutableBox.class);

        Throwable peThrown = catchThrowable(() -> PropertyExplorer.explore(spec));
        assertActionableAllowlistError(peThrown, "RootState.items[0]", MutableBox.class);
    }

    @Test
    void reqP3004_deepPathErrorMessageIncludesExactRootQualifiedPathWithoutDoubleDots() {
        DeepPathSpec spec = new DeepPathSpec();

        Throwable mcThrown = catchThrowable(() -> JavaModelChecker.verify(spec));
        assertActionableAllowlistError(mcThrown, "Root.mid[0].map[k].opt.value", MutableBox.class);

        Throwable peThrown = catchThrowable(() -> PropertyExplorer.explore(spec));
        assertActionableAllowlistError(peThrown, "Root.mid[0].map[k].opt.value", MutableBox.class);
    }

    @Test
    void reqP3004_wrapperTrapAndNullArrayDiagnosticsUseRootQualifiedPaths() {
        List<String> unmodifiable = Collections.unmodifiableList(new ArrayList<>(List.of("a")));
        WrapperDiagnosticSpec wrapperSpec = new WrapperDiagnosticSpec(unmodifiable);

        Throwable wrapperThrown = catchThrowable(() -> JavaModelChecker.verify(wrapperSpec));
        assertThat(wrapperThrown).isInstanceOf(IllegalStateException.class);
        assertThat(wrapperThrown.getMessage())
                .as("Wrapper rejection must cite root-qualified path, concrete class, and immutable factory guidance")
                .contains("WrapperState.items")
                .doesNotContain("..")
                .doesNotContain("'.")
                .contains(unmodifiable.getClass().getName())
                .contains("List.of")
                .contains("copyOf");

        Throwable nullArrayThrown = catchThrowable(() -> JavaModelChecker.verify(new NullStringArraySpec()));
        assertThat(nullArrayThrown).isInstanceOf(IllegalStateException.class);
        assertThat(nullArrayThrown.getMessage())
                .as("Null-valued array component rejection must cite root-qualified path 'NullStringArrayState.tags'")
                .contains("NullStringArrayState.tags")
                .doesNotContain("..")
                .doesNotContain("'.");
    }
}
