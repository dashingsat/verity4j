package io.verity4j.core;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.verity4j.core.annotation.Action;
import io.verity4j.core.annotation.Arbitrary;
import io.verity4j.core.annotation.InitialState;
import io.verity4j.core.annotation.Invariant;
import io.verity4j.core.annotation.VerifiedWorkflow;
import io.verity4j.core.effect.Effect;
import io.verity4j.core.effect.StepResult;
import io.verity4j.core.engine.Violation;
import io.verity4j.core.property.PropertyExplorer;
import io.verity4j.core.property.PropertyOptions;
import io.verity4j.core.property.PropertyReport;
import java.util.HashSet;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;

/**
 * Phase 4 verification suite for REQ-P4-003 (Tier-2 Seed Reporting &amp; Opt-In Randomized Seeds).
 */
class PropertySeedAndReportingTest {

    private static final Pattern SEED_PATTERN = Pattern.compile("(?i)\\bseed\\s*[=:]\\s*(-?\\d+)");
    private static final Pattern TOKEN_PATTERN = Pattern.compile("(v4j1_[A-Za-z0-9_-]+)");

    record CounterState(int total) {}

    @VerifiedWorkflow(name = "SafeCounterSpec")
    static class SafeCounterSpec {
        @InitialState
        public CounterState initial() {
            return new CounterState(0);
        }

        @Action
        public StepResult<CounterState, Effect> add(
                CounterState s, @Arbitrary(min = 0, max = 10) int delta) {
            return StepResult.of(new CounterState(s.total() + delta), "add");
        }

        @Invariant("nonNegative")
        public boolean nonNegative(CounterState s) {
            return s.total() >= 0;
        }
    }

    @VerifiedWorkflow(name = "BuggyThresholdSpec")
    static class BuggyThresholdSpec {
        @InitialState
        public CounterState initial() {
            return new CounterState(0);
        }

        @Action
        public StepResult<CounterState, Effect> add(
                CounterState s, @Arbitrary(min = 1, max = 50) int delta) {
            return StepResult.of(new CounterState(s.total() + delta), "add");
        }

        @Invariant("belowThreshold")
        public boolean belowThreshold(CounterState s) {
            return s.total() < 30;
        }
    }

    @Test
    void defaultsRetainsDeterministicSeed42() {
        PropertyOptions defaults = PropertyOptions.defaults();
        assertThat(defaults.seed()).isEqualTo(42L);
    }

    @Test
    void withRandomSeedProducesFreshHighEntropySeedsWithoutMutatingOriginal() {
        PropertyOptions base = PropertyOptions.defaults()
                .withTrials(35)
                .withMaxStepsPerTrial(12)
                .withShrinkOnFailure(false)
                .withMaxShrinkIterations(77);

        Set<Long> observedSeeds = new HashSet<>();
        for (int i = 0; i < 16; i++) {
            PropertyOptions randomized = base.withRandomSeed();
            assertThat(base.seed())
                    .as("Original PropertyOptions must not be mutated by withRandomSeed()")
                    .isEqualTo(42L);
            assertThat(randomized.trials()).isEqualTo(35);
            assertThat(randomized.maxStepsPerTrial()).isEqualTo(12);
            assertThat(randomized.shrinkOnFailure()).isFalse();
            assertThat(randomized.maxShrinkIterations()).isEqualTo(77);
            observedSeeds.add(randomized.seed());
        }

        assertThat(observedSeeds.size())
                .as("16 rapid consecutive withRandomSeed() calls must produce >= 14 distinct high-entropy seeds")
                .isGreaterThanOrEqualTo(14);
    }

    @Test
    void exploreReportExposesExactSeedForPassingAndFailingRunsIncludingExtremeSeeds() {
        long[] extremeSeeds = new long[] {42L, Long.MIN_VALUE, Long.MAX_VALUE, 0L, -1L, 987_654_321_012L};

        for (long seed : extremeSeeds) {
            PropertyOptions opts = PropertyOptions.defaults()
                    .withTrials(15)
                    .withMaxStepsPerTrial(10)
                    .withSeed(seed);

            PropertyReport<CounterState> passReport =
                    PropertyExplorer.explore(new SafeCounterSpec(), opts);
            assertThat(passReport.passed()).isTrue();
            assertThat(passReport.seed())
                    .as("Passing explore report must expose exact configured seed %d", seed)
                    .isEqualTo(seed);

            PropertyReport<CounterState> failReport =
                    PropertyExplorer.explore(new BuggyThresholdSpec(), opts);
            assertThat(failReport.passed()).isFalse();
            assertThat(failReport.seed())
                    .as("Failing explore report must expose exact configured seed %d", seed)
                    .isEqualTo(seed);
        }

        // Also verify withRandomSeed() propagates its chosen seed into PropertyReport.seed()
        PropertyOptions randomOpts = PropertyOptions.defaults()
                .withTrials(25)
                .withMaxStepsPerTrial(10)
                .withRandomSeed();
        PropertyReport<CounterState> randomReport =
                PropertyExplorer.explore(new BuggyThresholdSpec(), randomOpts);
        assertThat(randomReport.passed()).isFalse();
        assertThat(randomReport.seed()).isEqualTo(randomOpts.seed());
    }

    @Test
    void replayReportReturnsZeroSentinelSeedForTwoArgAndThreeArgOverloads() {
        BuggyThresholdSpec buggySpec = new BuggyThresholdSpec();
        PropertyOptions exploreOpts = PropertyOptions.defaults()
                .withTrials(30)
                .withMaxStepsPerTrial(15)
                .withSeed(777_888_999L);

        PropertyReport<CounterState> failed = PropertyExplorer.explore(buggySpec, exploreOpts);
        assertThat(failed.passed()).isFalse();
        assertThat(failed.seed()).isEqualTo(777_888_999L);
        assertThat(failed.replayToken()).startsWith("v4j1_");

        // 2-arg replay returns 0L sentinel
        PropertyReport<CounterState> replay2 = PropertyExplorer.replay(buggySpec, failed.replayToken());
        assertThat(replay2.passed()).isFalse();
        assertThat(replay2.seed())
                .as("2-arg replay(...) must report 0L sentinel seed")
                .isEqualTo(0L);

        // 3-arg replay returns 0L sentinel even when options.seed() is non-zero
        PropertyReport<CounterState> replay3Fail = PropertyExplorer.replay(
                buggySpec,
                failed.replayToken(),
                PropertyOptions.defaults().withSeed(999_111_222L));
        assertThat(replay3Fail.passed()).isFalse();
        assertThat(replay3Fail.seed())
                .as("3-arg replay(...) on failing trace must report 0L sentinel seed regardless of options.seed()")
                .isEqualTo(0L);

        // 3-arg replay on a passing spec also returns 0L sentinel
        PropertyReport<CounterState> replay3Pass = PropertyExplorer.replay(
                new SafeCounterSpec(),
                failed.replayToken(),
                PropertyOptions.defaults().withSeed(Long.MAX_VALUE));
        assertThat(replay3Pass.passed()).isTrue();
        assertThat(replay3Pass.seed())
                .as("3-arg replay(...) on passing trace must report 0L sentinel seed")
                .isEqualTo(0L);
    }

    @Test
    void assertPassedFailureMessageIncludesExactSeedAndLiveReplayableToken() {
        BuggyThresholdSpec spec = new BuggyThresholdSpec();

        for (long seed : new long[] {42L, -9_876_543_210_123L, Long.MAX_VALUE}) {
            PropertyOptions opts = PropertyOptions.defaults()
                    .withTrials(30)
                    .withMaxStepsPerTrial(15)
                    .withSeed(seed);
            PropertyReport<CounterState> report = PropertyExplorer.explore(spec, opts);
            assertThat(report.passed()).isFalse();
            assertThat(report.seed()).isEqualTo(seed);
            assertThat(report.replayToken()).startsWith("v4j1_");

            final String[] capturedMessage = new String[1];
            assertThatThrownBy(report::assertPassed)
                    .isInstanceOf(AssertionError.class)
                    .satisfies(err -> capturedMessage[0] = err.getMessage());

            String msg = capturedMessage[0];
            assertThat(msg).isNotNull();

            Matcher seedMatcher = SEED_PATTERN.matcher(msg);
            assertThat(seedMatcher.find())
                    .as("assertPassed() failure message must report active seed for seed=%d:\n%s", seed, msg)
                    .isTrue();
            assertThat(Long.parseLong(seedMatcher.group(1)))
                    .as("Parsed seed from assertPassed() message must equal active seed")
                    .isEqualTo(seed);

            Matcher tokenMatcher = TOKEN_PATTERN.matcher(msg);
            assertThat(tokenMatcher.find())
                    .as("assertPassed() failure message must include v4j1_ replay token:\n%s", msg)
                    .isTrue();
            String parsedToken = tokenMatcher.group(1);
            assertThat(parsedToken).isEqualTo(report.replayToken());

            // Live replay the token parsed directly from AssertionError message
            PropertyReport<CounterState> replayed = PropertyExplorer.replay(spec, parsedToken);
            assertThat(replayed.passed()).isFalse();
            assertThat(replayed.seed()).isEqualTo(0L);
            assertThat(replayed.failure()).isNotNull();
            assertThat(replayed.failure().kind()).isEqualTo(Violation.Kind.INVARIANT);
            assertThat(replayed.failure().propertyName()).isEqualTo("belowThreshold");
            assertThat(replayed.failure().prefix().finalState())
                    .isEqualTo(report.failure().prefix().finalState());
        }
    }
}
