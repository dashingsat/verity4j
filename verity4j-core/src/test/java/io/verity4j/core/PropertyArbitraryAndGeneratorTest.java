package io.verity4j.core;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.verity4j.core.annotation.Action;
import io.verity4j.core.annotation.Arbitrary;
import io.verity4j.core.annotation.Domain;
import io.verity4j.core.annotation.InitialState;
import io.verity4j.core.annotation.Invariant;
import io.verity4j.core.annotation.VerifiedWorkflow;
import io.verity4j.core.effect.Effect;
import io.verity4j.core.effect.StepResult;
import io.verity4j.core.engine.Violation;
import io.verity4j.core.property.ArbitraryGenerator;
import io.verity4j.core.property.ChoiceTape;
import io.verity4j.core.property.PropertyExplorer;
import io.verity4j.core.property.PropertyOptions;
import io.verity4j.core.property.PropertyReport;
import java.time.Instant;
import java.time.LocalDate;
import java.util.HashSet;
import java.util.Objects;
import java.util.Random;
import java.util.Set;
import org.junit.jupiter.api.Test;

/**
 * Phase 4 verification suite for REQ-P4-004 (Extensible {@code @Arbitrary} Types &amp; Custom
 * {@link ArbitraryGenerator} Registration).
 */
class PropertyArbitraryAndGeneratorTest {

    // =========================================================================
    // 1. Public ChoiceTape.chooseLong(min, max) from external package
    // =========================================================================

    @Test
    void choiceTapeChooseLongIsPublicAndHandlesNegativeAndFullRangeSpans() {
        ChoiceTape tape = ChoiceTape.random(new Random(2026L), 256);

        long singleton = tape.chooseLong(42L, 42L);
        long negative = tape.chooseLong(-10_000L, -5L);
        long crossZero = tape.chooseLong(-100L, 100L);
        long fullRange1 = tape.chooseLong(Long.MIN_VALUE, Long.MAX_VALUE);
        long fullRange2 = tape.chooseLong(Long.MIN_VALUE, Long.MAX_VALUE);
        long nearMax = tape.chooseLong(Long.MAX_VALUE - 10L, Long.MAX_VALUE);
        long nearMin = tape.chooseLong(Long.MIN_VALUE, Long.MIN_VALUE + 10L);

        assertThat(singleton).isEqualTo(42L);
        assertThat(negative).isBetween(-10_000L, -5L);
        assertThat(crossZero).isBetween(-100L, 100L);
        assertThat(nearMax).isBetween(Long.MAX_VALUE - 10L, Long.MAX_VALUE);
        assertThat(nearMin).isBetween(Long.MIN_VALUE, Long.MIN_VALUE + 10L);

        assertThatThrownBy(() -> tape.chooseLong(10L, 9L))
                .isInstanceOf(IllegalArgumentException.class);

        String token = tape.encodeToken();
        ChoiceTape decoded = ChoiceTape.decodeToken(token);
        assertThat(decoded.chooseLong(42L, 42L)).isEqualTo(singleton);
        assertThat(decoded.chooseLong(-10_000L, -5L)).isEqualTo(negative);
        assertThat(decoded.chooseLong(-100L, 100L)).isEqualTo(crossZero);
        assertThat(decoded.chooseLong(Long.MIN_VALUE, Long.MAX_VALUE)).isEqualTo(fullRange1);
        assertThat(decoded.chooseLong(Long.MIN_VALUE, Long.MAX_VALUE)).isEqualTo(fullRange2);
        assertThat(decoded.chooseLong(Long.MAX_VALUE - 10L, Long.MAX_VALUE)).isEqualTo(nearMax);
        assertThat(decoded.chooseLong(Long.MIN_VALUE, Long.MIN_VALUE + 10L)).isEqualTo(nearMin);
    }

    // =========================================================================
    // 2. Native @Arbitrary on LocalDate
    // =========================================================================

    record DateState(LocalDate lastDate, int steps) {}

    @VerifiedWorkflow(name = "DefaultLocalDateSpec")
    static class DefaultLocalDateSpec {
        private final Set<LocalDate> observed;

        DefaultLocalDateSpec(Set<LocalDate> observed) {
            this.observed = observed;
        }

        @InitialState
        public DateState initial() {
            return new DateState(LocalDate.ofEpochDay(0), 0);
        }

        @Action
        public StepResult<DateState, Effect> recordDate(DateState s, @Arbitrary LocalDate date) {
            observed.add(date);
            return StepResult.of(new DateState(date, s.steps() + 1), "date");
        }

        @Invariant("withinDefaultEpochDayRange")
        public boolean withinDefaultEpochDayRange(DateState s) {
            long epochDay = s.lastDate().toEpochDay();
            return epochDay >= 0L && epochDay <= 36_524L;
        }
    }

    @VerifiedWorkflow(name = "ExplicitBoundedLocalDateSpec")
    static class ExplicitBoundedLocalDateSpec {
        private final Set<LocalDate> observed;

        ExplicitBoundedLocalDateSpec(Set<LocalDate> observed) {
            this.observed = observed;
        }

        @InitialState
        public DateState initial() {
            return new DateState(LocalDate.ofEpochDay(0), 0);
        }

        @Action
        public StepResult<DateState, Effect> recordDate(
                DateState s, @Arbitrary(min = -365, max = 365) LocalDate date) {
            observed.add(date);
            return StepResult.of(new DateState(date, s.steps() + 1), "date");
        }

        @Invariant("withinExplicitRange")
        public boolean withinExplicitRange(DateState s) {
            long epochDay = s.lastDate().toEpochDay();
            return epochDay >= -365L && epochDay <= 365L;
        }
    }

    @VerifiedWorkflow(name = "BuggyLocalDateSpec")
    static class BuggyLocalDateSpec {
        @InitialState
        public DateState initial() {
            return new DateState(LocalDate.of(1970, 1, 1), 0);
        }

        @Action
        public StepResult<DateState, Effect> setDate(DateState s, @Arbitrary LocalDate date) {
            return StepResult.of(new DateState(date, s.steps() + 1), "setDate");
        }

        @Invariant("beforeYear2050")
        public boolean beforeYear2050(DateState s) {
            return s.lastDate().getYear() < 2050;
        }
    }

    @VerifiedWorkflow(name = "LocalDateMinTooLowSpec")
    static class LocalDateMinTooLowSpec {
        @InitialState
        public DateState initial() {
            return new DateState(LocalDate.ofEpochDay(0), 0);
        }

        @Action
        public StepResult<DateState, Effect> bad(
                DateState s, @Arbitrary(min = -365_243_219_163L, max = 100L) LocalDate date) {
            return StepResult.of(new DateState(date, s.steps() + 1), "bad");
        }
    }

    @VerifiedWorkflow(name = "LocalDateMaxTooHighSpec")
    static class LocalDateMaxTooHighSpec {
        @InitialState
        public DateState initial() {
            return new DateState(LocalDate.ofEpochDay(0), 0);
        }

        @Action
        public StepResult<DateState, Effect> bad(
                DateState s, @Arbitrary(min = 0L, max = 365_241_780_472L) LocalDate date) {
            return StepResult.of(new DateState(date, s.steps() + 1), "bad");
        }
    }

    @VerifiedWorkflow(name = "LocalDateMinGreaterThanMaxSpec")
    static class LocalDateMinGreaterThanMaxSpec {
        @InitialState
        public DateState initial() {
            return new DateState(LocalDate.ofEpochDay(0), 0);
        }

        @Action
        public StepResult<DateState, Effect> bad(
                DateState s, @Arbitrary(min = 100L, max = 50L) LocalDate date) {
            return StepResult.of(new DateState(date, s.steps() + 1), "bad");
        }
    }

    @Test
    void nativeArbitraryLocalDateSupportsDefaultCapExplicitBoundsAndParseValidation() {
        // Sanity check boundary constants used in annotation attributes
        assertThat(-365_243_219_163L).isLessThan(LocalDate.MIN.toEpochDay());
        assertThat(365_241_780_472L).isGreaterThan(LocalDate.MAX.toEpochDay());

        // 1. Default @Arbitrary LocalDate caps upper bound at 36_524 (2069-12-31)
        Set<LocalDate> defaultObserved = new HashSet<>();
        PropertyReport<DateState> defaultReport = PropertyExplorer.explore(
                new DefaultLocalDateSpec(defaultObserved),
                PropertyOptions.defaults().withTrials(30).withMaxStepsPerTrial(10));
        assertThat(defaultReport.passed()).isTrue();
        assertThat(defaultObserved.size())
                .as("Default @Arbitrary LocalDate must draw diverse dates")
                .isGreaterThan(10);
        assertThat(defaultObserved).allSatisfy(d -> {
            assertThat(d).isBetween(LocalDate.of(1970, 1, 1), LocalDate.of(2069, 12, 31));
        });

        // 2. Explicit negative & positive bounds [-365, 365]
        Set<LocalDate> explicitObserved = new HashSet<>();
        PropertyReport<DateState> explicitReport = PropertyExplorer.explore(
                new ExplicitBoundedLocalDateSpec(explicitObserved),
                PropertyOptions.defaults().withTrials(40).withMaxStepsPerTrial(10));
        assertThat(explicitReport.passed()).isTrue();
        assertThat(explicitObserved).allSatisfy(d ->
                assertThat(d.toEpochDay()).isBetween(-365L, 365L));
        assertThat(explicitObserved)
                .as("Explicit negative min must produce pre-1970 LocalDates")
                .anyMatch(d -> d.toEpochDay() < 0L);
        assertThat(explicitObserved)
                .as("Explicit positive max must produce post-1970 LocalDates")
                .anyMatch(d -> d.toEpochDay() > 0L);

        // 3. Failing LocalDate spec shrinks and replays deterministically
        BuggyLocalDateSpec buggyDateSpec = new BuggyLocalDateSpec();
        PropertyReport<DateState> buggyDateReport = PropertyExplorer.explore(
                buggyDateSpec,
                PropertyOptions.defaults().withTrials(50).withMaxStepsPerTrial(10));
        assertThat(buggyDateReport.passed()).isFalse();
        assertThat(buggyDateReport.replayToken()).startsWith("v4j1_");
        PropertyReport<DateState> replayedDate =
                PropertyExplorer.replay(buggyDateSpec, buggyDateReport.replayToken());
        assertThat(replayedDate.passed()).isFalse();
        assertThat(replayedDate.failure().prefix().finalState())
                .isEqualTo(buggyDateReport.failure().prefix().finalState());

        // 4. Parse-time validation of out-of-range and inverted LocalDate bounds
        assertThatThrownBy(() -> PropertyExplorer.explore(new LocalDateMinTooLowSpec()))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> PropertyExplorer.explore(new LocalDateMaxTooHighSpec()))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> PropertyExplorer.explore(new LocalDateMinGreaterThanMaxSpec()))
                .isInstanceOf(IllegalArgumentException.class);
    }

    // =========================================================================
    // 3. Native @Arbitrary on Instant
    // =========================================================================

    record InstantState(Instant lastInstant, int steps) {}

    @VerifiedWorkflow(name = "DefaultInstantSpec")
    static class DefaultInstantSpec {
        private final Set<Instant> observed;

        DefaultInstantSpec(Set<Instant> observed) {
            this.observed = observed;
        }

        @InitialState
        public InstantState initial() {
            return new InstantState(Instant.EPOCH, 0);
        }

        @Action
        public StepResult<InstantState, Effect> recordInstant(
                InstantState s, @Arbitrary Instant instant) {
            observed.add(instant);
            return StepResult.of(new InstantState(instant, s.steps() + 1), "instant");
        }

        @Invariant("withinDefaultEpochSeconds")
        public boolean withinDefaultEpochSeconds(InstantState s) {
            long sec = s.lastInstant().getEpochSecond();
            return sec >= 0L && sec <= 1_000_000L;
        }
    }

    @VerifiedWorkflow(name = "WideInstantSpec")
    static class WideInstantSpec {
        private final Set<Instant> observed;

        WideInstantSpec(Set<Instant> observed) {
            this.observed = observed;
        }

        @InitialState
        public InstantState initial() {
            return new InstantState(Instant.EPOCH, 0);
        }

        @Action
        public StepResult<InstantState, Effect> recordWide(
                InstantState s,
                @Arbitrary(min = -86_400L, max = 1_800_000_000L) Instant instant) {
            observed.add(instant);
            return StepResult.of(new InstantState(instant, s.steps() + 1), "wide");
        }

        @Invariant("withinWideBounds")
        public boolean withinWideBounds(InstantState s) {
            long sec = s.lastInstant().getEpochSecond();
            return sec >= -86_400L && sec <= 1_800_000_000L;
        }
    }

    @VerifiedWorkflow(name = "BalancedNegativeInstantSpec")
    static class BalancedNegativeInstantSpec {
        private final Set<Instant> observed;

        BalancedNegativeInstantSpec(Set<Instant> observed) {
            this.observed = observed;
        }

        @InitialState
        public InstantState initial() {
            return new InstantState(Instant.EPOCH, 0);
        }

        @Action
        public StepResult<InstantState, Effect> recordSigned(
                InstantState s, @Arbitrary(min = -86_400L, max = 86_400L) Instant instant) {
            observed.add(instant);
            return StepResult.of(new InstantState(instant, s.steps() + 1), "signed");
        }

        @Invariant("withinSignedBounds")
        public boolean withinSignedBounds(InstantState s) {
            long sec = s.lastInstant().getEpochSecond();
            return sec >= -86_400L && sec <= 86_400L;
        }
    }

    @VerifiedWorkflow(name = "InstantMinTooLowSpec")
    static class InstantMinTooLowSpec {
        @InitialState
        public InstantState initial() {
            return new InstantState(Instant.EPOCH, 0);
        }

        @Action
        public StepResult<InstantState, Effect> bad(
                InstantState s,
                @Arbitrary(min = -31_557_014_167_219_201L, max = 100L) Instant instant) {
            return StepResult.of(new InstantState(instant, s.steps() + 1), "bad");
        }
    }

    @VerifiedWorkflow(name = "InstantMaxTooHighSpec")
    static class InstantMaxTooHighSpec {
        @InitialState
        public InstantState initial() {
            return new InstantState(Instant.EPOCH, 0);
        }

        @Action
        public StepResult<InstantState, Effect> bad(
                InstantState s,
                @Arbitrary(min = 0L, max = 31_556_889_864_403_200L) Instant instant) {
            return StepResult.of(new InstantState(instant, s.steps() + 1), "bad");
        }
    }

    @VerifiedWorkflow(name = "InstantMinGreaterThanMaxSpec")
    static class InstantMinGreaterThanMaxSpec {
        @InitialState
        public InstantState initial() {
            return new InstantState(Instant.EPOCH, 0);
        }

        @Action
        public StepResult<InstantState, Effect> bad(
                InstantState s, @Arbitrary(min = 500L, max = 100L) Instant instant) {
            return StepResult.of(new InstantState(instant, s.steps() + 1), "bad");
        }
    }

    @Test
    void nativeArbitraryInstantSupportsDefaultBoundsExplicitBoundsAndParseValidation() {
        assertThat(-31_557_014_167_219_201L).isLessThan(Instant.MIN.getEpochSecond());
        assertThat(31_556_889_864_403_200L).isGreaterThan(Instant.MAX.getEpochSecond());

        // 1. Default @Arbitrary Instant spans [0, 1_000_000]
        Set<Instant> defaultObserved = new HashSet<>();
        PropertyReport<InstantState> defaultReport = PropertyExplorer.explore(
                new DefaultInstantSpec(defaultObserved),
                PropertyOptions.defaults().withTrials(30).withMaxStepsPerTrial(10));
        assertThat(defaultReport.passed()).isTrue();
        assertThat(defaultObserved.size()).isGreaterThan(10);
        assertThat(defaultObserved).allSatisfy(inst ->
                assertThat(inst.getEpochSecond()).isBetween(0L, 1_000_000L));

        // 2. Wide bounds [-86_400, 1_800_000_000]
        Set<Instant> wideObserved = new HashSet<>();
        PropertyReport<InstantState> wideReport = PropertyExplorer.explore(
                new WideInstantSpec(wideObserved),
                PropertyOptions.defaults().withTrials(30).withMaxStepsPerTrial(10));
        assertThat(wideReport.passed()).isTrue();
        assertThat(wideObserved).allSatisfy(inst ->
                assertThat(inst.getEpochSecond()).isBetween(-86_400L, 1_800_000_000L));
        assertThat(wideObserved)
                .as("Wide explicit Instant bounds must allow values beyond default 1_000_000")
                .anyMatch(inst -> inst.getEpochSecond() > 1_000_000L);

        // 3. Signed negative & positive epoch seconds [-86_400, 86_400]
        Set<Instant> signedObserved = new HashSet<>();
        PropertyReport<InstantState> signedReport = PropertyExplorer.explore(
                new BalancedNegativeInstantSpec(signedObserved),
                PropertyOptions.defaults().withTrials(30).withMaxStepsPerTrial(10));
        assertThat(signedReport.passed()).isTrue();
        assertThat(signedObserved).anyMatch(inst -> inst.getEpochSecond() < 0L);
        assertThat(signedObserved).anyMatch(inst -> inst.getEpochSecond() > 0L);

        // 4. Parse-time validation of out-of-range and inverted Instant bounds
        assertThatThrownBy(() -> PropertyExplorer.explore(new InstantMinTooLowSpec()))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> PropertyExplorer.explore(new InstantMaxTooHighSpec()))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> PropertyExplorer.explore(new InstantMinGreaterThanMaxSpec()))
                .isInstanceOf(IllegalArgumentException.class);
    }

    // =========================================================================
    // 4. Native @Arbitrary on boolean/Boolean and Enum
    // =========================================================================

    enum SampleTier {
        FREE,
        PRO,
        ENTERPRISE
    }

    record BoolEnumState(boolean prim, Boolean boxed, SampleTier tier) {}

    @VerifiedWorkflow(name = "ArbitraryBoolAndEnumSpec")
    static class ArbitraryBoolAndEnumSpec {
        private final Set<Boolean> primSeen = new HashSet<>();
        private final Set<Boolean> boxedSeen = new HashSet<>();
        private final Set<SampleTier> tierSeen = new HashSet<>();

        @InitialState
        public BoolEnumState initial() {
            return new BoolEnumState(false, Boolean.FALSE, SampleTier.FREE);
        }

        @Action
        public StepResult<BoolEnumState, Effect> step(
                BoolEnumState s,
                @Arbitrary boolean prim,
                @Arbitrary Boolean boxed,
                @Arbitrary SampleTier tier) {
            primSeen.add(prim);
            boxedSeen.add(boxed);
            tierSeen.add(tier);
            return StepResult.of(new BoolEnumState(prim, boxed, tier), "step");
        }

        @Invariant("nonNull")
        public boolean nonNull(BoolEnumState s) {
            return s.boxed() != null && s.tier() != null;
        }
    }

    @Test
    void nativeArbitrarySupportsBooleanBoxedBooleanAndEnum() {
        ArbitraryBoolAndEnumSpec spec = new ArbitraryBoolAndEnumSpec();
        PropertyReport<BoolEnumState> report = PropertyExplorer.explore(
                spec, PropertyOptions.defaults().withTrials(30).withMaxStepsPerTrial(10));

        assertThat(report.passed()).isTrue();
        assertThat(spec.primSeen).containsExactlyInAnyOrder(true, false);
        assertThat(spec.boxedSeen).containsExactlyInAnyOrder(Boolean.TRUE, Boolean.FALSE);
        assertThat(spec.tierSeen).containsExactlyInAnyOrder(SampleTier.FREE, SampleTier.PRO, SampleTier.ENTERPRISE);
    }

    // =========================================================================
    // 5. Custom ArbitraryGenerator registration, shrinking, replay, precedence
    // =========================================================================

    @Test
    void withGeneratorRejectsNullTypeOrNullGenerator() {
        PropertyOptions defaults = PropertyOptions.defaults();
        assertThatThrownBy(() -> defaults.withGenerator(null, tape -> "x"))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> defaults.withGenerator(String.class, null))
                .isInstanceOf(IllegalArgumentException.class);
    }

    public record CustomOrder(long orderId, int quantity, String sku) {}

    record OrderPipelineState(int stage, int noiseCount, CustomOrder lastOrder, boolean bugged) {}

    @VerifiedWorkflow(name = "CustomOrderBuggySpec")
    static class CustomOrderBuggySpec {
        @InitialState
        public OrderPipelineState initial() {
            return new OrderPipelineState(0, 0, new CustomOrder(0L, 0, ""), false);
        }

        @Action
        public StepResult<OrderPipelineState, Effect> noiseA(
                OrderPipelineState s, @Arbitrary CustomOrder order) {
            return StepResult.of(new OrderPipelineState(s.stage(), s.noiseCount() + 1, order, s.bugged()), "noise");
        }

        @Action
        public StepResult<OrderPipelineState, Effect> noiseB(
                OrderPipelineState s, @Arbitrary CustomOrder order) {
            return StepResult.of(new OrderPipelineState(s.stage(), s.noiseCount() + 1, order, s.bugged()), "noise");
        }

        @Action
        public StepResult<OrderPipelineState, Effect> noiseC(
                OrderPipelineState s, @Arbitrary CustomOrder order) {
            return StepResult.of(new OrderPipelineState(s.stage(), s.noiseCount() + 1, order, s.bugged()), "noise");
        }

        @Action
        public StepResult<OrderPipelineState, Effect> noiseD(
                OrderPipelineState s, @Arbitrary CustomOrder order) {
            return StepResult.of(new OrderPipelineState(s.stage(), s.noiseCount() + 1, order, s.bugged()), "noise");
        }

        @Action
        public StepResult<OrderPipelineState, Effect> noiseE(
                OrderPipelineState s, @Arbitrary CustomOrder order) {
            return StepResult.of(new OrderPipelineState(s.stage(), s.noiseCount() + 1, order, s.bugged()), "noise");
        }

        @Action
        public StepResult<OrderPipelineState, Effect> noiseF(
                OrderPipelineState s, @Arbitrary CustomOrder order) {
            return StepResult.of(new OrderPipelineState(s.stage(), s.noiseCount() + 1, order, s.bugged()), "noise");
        }

        @Action
        public StepResult<OrderPipelineState, Effect> stage1(
                OrderPipelineState s, @Arbitrary CustomOrder order) {
            if (s.stage() != 0) {
                return StepResult.disabled();
            }
            return StepResult.of(new OrderPipelineState(1, s.noiseCount(), order, false), "stage1");
        }

        @Action
        public StepResult<OrderPipelineState, Effect> stage2(
                OrderPipelineState s, @Arbitrary CustomOrder order) {
            if (s.stage() != 1) {
                return StepResult.disabled();
            }
            return StepResult.of(new OrderPipelineState(2, s.noiseCount(), order, false), "stage2");
        }

        @Action
        public StepResult<OrderPipelineState, Effect> triggerBug(
                OrderPipelineState s, @Arbitrary CustomOrder order) {
            if (s.stage() != 2) {
                return StepResult.disabled();
            }
            boolean hit = order.quantity() >= 10;
            return StepResult.of(new OrderPipelineState(2, s.noiseCount(), order, hit), "trigger");
        }

        @Invariant("noPipelineBug")
        public boolean noPipelineBug(OrderPipelineState s) {
            return !s.bugged();
        }
    }

    @Test
    void customMultiDrawGeneratorExploresShrinksAndReplaysDeterministically() {
        ArbitraryGenerator<CustomOrder> orderGen = tape -> new CustomOrder(
                tape.chooseLong(1L, 1_000_000L),
                tape.chooseInt(1, 500),
                tape.chooseString(12));

        PropertyOptions options = PropertyOptions.defaults()
                .withTrials(200)
                .withMaxStepsPerTrial(60)
                .withMaxShrinkIterations(500)
                .withGenerator(CustomOrder.class, orderGen);

        CustomOrderBuggySpec spec = new CustomOrderBuggySpec();
        PropertyReport<OrderPipelineState> report = PropertyExplorer.explore(spec, options);

        assertThat(report.passed()).isFalse();
        assertThat(report.failure()).isNotNull();
        assertThat(report.failure().kind()).isEqualTo(Violation.Kind.INVARIANT);
        assertThat(report.failure().propertyName()).isEqualTo("noPipelineBug");
        assertThat(report.shrunkFailingSteps())
                .as("Multi-draw custom generator counterexample must shrink strictly smaller than original trace")
                .isLessThan(report.originalFailingSteps())
                .isEqualTo(3);
        assertThat(report.replayToken()).startsWith("v4j1_");

        // Replay WITH custom generator succeeds and reproduces exact failing state
        PropertyReport<OrderPipelineState> replayed =
                PropertyExplorer.replay(spec, report.replayToken(), options);
        assertThat(replayed.passed()).isFalse();
        assertThat(replayed.seed()).isEqualTo(0L);
        assertThat(replayed.failure().kind()).isEqualTo(Violation.Kind.INVARIANT);
        assertThat(replayed.failure().propertyName()).isEqualTo("noPipelineBug");
        assertThat(replayed.failure().prefix().steps()).hasSize(report.shrunkFailingSteps());
        assertThat(replayed.failure().prefix().finalState())
                .isEqualTo(report.failure().prefix().finalState());

        // Replay WITHOUT custom generator fails with IllegalArgumentException
        assertThatThrownBy(() -> PropertyExplorer.replay(spec, report.replayToken()))
                .as("Replaying custom @Arbitrary type without registered generator must throw IllegalArgumentException")
                .isInstanceOf(IllegalArgumentException.class);
    }

    /** Custom immutable non-record value class verifying replay honors both custom generators and allowedValueTypes. */
    public static final class CustomMoney {
        private final long cents;

        public CustomMoney(long cents) {
            this.cents = cents;
        }

        public long cents() {
            return cents;
        }

        @Override
        public boolean equals(Object o) {
            return (o instanceof CustomMoney other) && this.cents == other.cents;
        }

        @Override
        public int hashCode() {
            return Objects.hash(cents);
        }

        @Override
        public String toString() {
            return "CustomMoney[" + cents + "]";
        }
    }

    record MoneyState(CustomMoney balance) {}

    @VerifiedWorkflow(name = "CustomAllowedValueTypeSpec")
    static class CustomAllowedValueTypeSpec {
        @InitialState
        public MoneyState initial() {
            return new MoneyState(new CustomMoney(0L));
        }

        @Action
        public StepResult<MoneyState, Effect> credit(
                MoneyState s, @Arbitrary CustomMoney deposit) {
            return StepResult.of(new MoneyState(new CustomMoney(s.balance().cents() + deposit.cents())), "credit");
        }

        @Invariant("underCap")
        public boolean underCap(MoneyState s) {
            return s.balance().cents() < 500L;
        }
    }

    @Test
    void replayUsesSuppliedOptionsIncludingAllowedValueTypesAndCustomGenerators() {
        PropertyOptions options = PropertyOptions.defaults()
                .withTrials(50)
                .withMaxStepsPerTrial(10)
                .withAllowedValueTypes(CustomMoney.class)
                .withGenerator(CustomMoney.class, tape -> new CustomMoney(tape.chooseLong(100L, 400L)));

        CustomAllowedValueTypeSpec spec = new CustomAllowedValueTypeSpec();
        PropertyReport<MoneyState> report = PropertyExplorer.explore(spec, options);

        assertThat(report.passed()).isFalse();
        assertThat(report.replayToken()).startsWith("v4j1_");

        PropertyReport<MoneyState> replayed =
                PropertyExplorer.replay(spec, report.replayToken(), options);
        assertThat(replayed.passed()).isFalse();
        assertThat(replayed.failure().prefix().finalState())
                .isEqualTo(report.failure().prefix().finalState());
    }

    // =========================================================================
    // 6. Precedence over built-in @Arbitrary types & duplicate last-write-wins
    // =========================================================================

    record OverrideState(String arbStr, String domainStr, LocalDate date) {}

    @VerifiedWorkflow(name = "PrecedenceSpec")
    static class PrecedenceSpec {
        private final Set<String> arbStrings = new HashSet<>();
        private final Set<String> domainStrings = new HashSet<>();
        private final Set<LocalDate> dates = new HashSet<>();

        @InitialState
        public OverrideState initial() {
            return new OverrideState("CUSTOM-0", "alpha", LocalDate.of(2099, 1, 1));
        }

        @Action
        public StepResult<OverrideState, Effect> step(
                OverrideState s,
                @Arbitrary String arbStr,
                @Domain({"alpha", "beta"}) String domainStr,
                @Arbitrary LocalDate date) {
            arbStrings.add(arbStr);
            domainStrings.add(domainStr);
            dates.add(date);
            return StepResult.of(new OverrideState(arbStr, domainStr, date), "step");
        }

        @Invariant("customGeneratorsAppliedOnlyToArbitraryParams")
        public boolean customGeneratorsAppliedOnlyToArbitraryParams(OverrideState s) {
            return s.arbStr().startsWith("CUSTOM-")
                    && ("alpha".equals(s.domainStr()) || "beta".equals(s.domainStr()))
                    && s.date().getYear() == 2099;
        }
    }

    @Test
    void customGeneratorTakesPrecedenceOverBuiltInArbitraryTypesWithoutHijackingDomain() {
        PropertyOptions options = PropertyOptions.defaults()
                .withTrials(25)
                .withMaxStepsPerTrial(8)
                .withGenerator(String.class, tape -> "CUSTOM-" + tape.chooseInt(10, 20))
                .withGenerator(LocalDate.class, tape -> LocalDate.of(2099, 1, 1).plusDays(tape.chooseInt(0, 5)));

        PrecedenceSpec spec = new PrecedenceSpec();
        PropertyReport<OverrideState> report = PropertyExplorer.explore(spec, options);

        assertThat(report.passed()).isTrue();
        assertThat(spec.arbStrings).isNotEmpty().allMatch(s -> s.startsWith("CUSTOM-"));
        assertThat(spec.domainStrings).containsExactlyInAnyOrder("alpha", "beta");
        assertThat(spec.dates).isNotEmpty().allMatch(d -> d.getYear() == 2099);
    }

    record TagState(String label) {}

    @VerifiedWorkflow(name = "SingleStringCaptureSpec")
    static class SingleStringCaptureSpec {
        private final Set<String> observed = new HashSet<>();

        @InitialState
        public TagState initial() {
            return new TagState("");
        }

        @Action
        public StepResult<TagState, Effect> capture(TagState s, @Arbitrary String label) {
            observed.add(label);
            return StepResult.of(new TagState(label), "capture");
        }
    }

    @Test
    void duplicateGeneratorRegistrationUsesLastWriteWinsWithoutMutatingOriginal() {
        PropertyOptions first = PropertyOptions.defaults()
                .withTrials(10)
                .withMaxStepsPerTrial(5)
                .withGenerator(String.class, tape -> "FIRST");
        PropertyOptions second = first.withGenerator(String.class, tape -> "SECOND");

        SingleStringCaptureSpec specSecond = new SingleStringCaptureSpec();
        PropertyReport<TagState> rSecond = PropertyExplorer.explore(specSecond, second);
        assertThat(rSecond.passed()).isTrue();
        assertThat(specSecond.observed).containsExactly("SECOND");

        SingleStringCaptureSpec specFirst = new SingleStringCaptureSpec();
        PropertyReport<TagState> rFirst = PropertyExplorer.explore(specFirst, first);
        assertThat(rFirst.passed()).isTrue();
        assertThat(specFirst.observed)
                .as("Original PropertyOptions must remain immutable after subsequent withGenerator()")
                .containsExactly("FIRST");
    }

    // =========================================================================
    // 7. Zero-choice constant generator: explore, shrink without hanging, replay
    // =========================================================================

    public record CustomTag(String code) {}

    record ConstantGenState(int step, CustomTag tag, boolean failed) {}

    @VerifiedWorkflow(name = "ZeroChoiceConstantGeneratorSpec")
    static class ZeroChoiceConstantGeneratorSpec {
        @InitialState
        public ConstantGenState initial() {
            return new ConstantGenState(0, new CustomTag("INIT"), false);
        }

        @Action
        public StepResult<ConstantGenState, Effect> noop(
                ConstantGenState s, @Arbitrary CustomTag tag) {
            return StepResult.of(new ConstantGenState(s.step() + 1, tag, s.failed()), "noop");
        }

        @Action
        public StepResult<ConstantGenState, Effect> failWithConst(
                ConstantGenState s, @Arbitrary CustomTag tag) {
            return StepResult.of(new ConstantGenState(s.step() + 1, tag, "CONST".equals(tag.code())), "fail");
        }

        @Invariant("notFailed")
        public boolean notFailed(ConstantGenState s) {
            return !s.failed();
        }
    }

    @Test
    void zeroChoiceConstantGeneratorExploresShrinksWithoutHangingAndReplaysCleanly() {
        PropertyOptions options = PropertyOptions.defaults()
                .withTrials(30)
                .withMaxStepsPerTrial(15)
                .withMaxShrinkIterations(200)
                .withGenerator(CustomTag.class, tape -> new CustomTag("CONST"));

        ZeroChoiceConstantGeneratorSpec spec = new ZeroChoiceConstantGeneratorSpec();
        PropertyReport<ConstantGenState> report = PropertyExplorer.explore(spec, options);

        assertThat(report.passed()).isFalse();
        assertThat(report.shrunkFailingSteps()).isEqualTo(1);
        assertThat(report.replayToken()).startsWith("v4j1_");

        PropertyReport<ConstantGenState> replayed =
                PropertyExplorer.replay(spec, report.replayToken(), options);
        assertThat(replayed.passed()).isFalse();
        assertThat(replayed.failure().prefix().finalState())
                .isEqualTo(report.failure().prefix().finalState());
        assertThat(((ConstantGenState) replayed.failure().prefix().finalState()).tag())
                .isEqualTo(new CustomTag("CONST"));
    }
}
