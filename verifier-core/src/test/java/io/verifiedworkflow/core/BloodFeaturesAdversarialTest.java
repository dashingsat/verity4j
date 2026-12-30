package io.verifiedworkflow.core;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.verifiedworkflow.core.annotation.Absorbing;
import io.verifiedworkflow.core.annotation.Action;
import io.verifiedworkflow.core.annotation.Arbitrary;
import io.verifiedworkflow.core.annotation.InitialState;
import io.verifiedworkflow.core.annotation.Invariant;
import io.verifiedworkflow.core.annotation.Range;
import io.verifiedworkflow.core.annotation.StepInvariant;
import io.verifiedworkflow.core.annotation.VerifiedWorkflow;
import io.verifiedworkflow.core.effect.Effect;
import io.verifiedworkflow.core.effect.EffectDispatcher;
import io.verifiedworkflow.core.effect.Outcome;
import io.verifiedworkflow.core.effect.StepResult;
import io.verifiedworkflow.core.engine.DeadEffectAuditor;
import io.verifiedworkflow.core.engine.JavaModelChecker;
import io.verifiedworkflow.core.engine.VerificationOptions;
import io.verifiedworkflow.core.engine.VerificationReport;
import io.verifiedworkflow.core.engine.Violation;
import io.verifiedworkflow.core.property.ChoiceTape;
import io.verifiedworkflow.core.property.PropertyExplorer;
import io.verifiedworkflow.core.property.PropertyOptions;
import io.verifiedworkflow.core.property.PropertyReport;
import io.verifiedworkflow.core.purity.PurityRules;
import io.verifiedworkflow.core.purity.fixtures.custom_forbidden_framework.AllowedValue;
import java.math.BigDecimal;
import java.util.Arrays;
import java.util.Base64;
import java.util.List;
import java.util.Random;
import org.junit.jupiter.api.Test;

/**
 * Independent adversarial verification suite for Phase 9 (Blood-inspired verifier-core v2):
 * REQ-V2-BLD-001 through REQ-V2-BLD-005, REQ-V2-BLD-007, and ADV-V2-BLD-01 through ADV-V2-BLD-04.
 */
class BloodFeaturesAdversarialTest {

    private static final String FIXTURES_ROOT = "io.verifiedworkflow.core.purity.fixtures.";
    private static final String CUSTOM_FORBIDDEN_PKG =
            FIXTURES_ROOT + "custom_forbidden_framework..";

    // =========================================================================
    // 1 & 2. REQ-V2-BLD-001 & ADV-V2-BLD-01: ChoiceTape & vw1_ Replay Tokens
    // =========================================================================

    @Test
    void choiceTapeRoundTripsAllGeneratorsAndTokens() {
        List<String> palette = List.of("alpha", "beta", "gamma", "delta");
        ChoiceTape original = ChoiceTape.random(new Random(12345L), 256);

        int boundedInt = original.chooseInt(-50, 50);
        int singletonInt = original.chooseInt(42, 42);
        int fullRangeInt1 = original.chooseInt(Integer.MIN_VALUE, Integer.MAX_VALUE);
        int fullRangeInt2 = original.chooseInt(Integer.MIN_VALUE, Integer.MAX_VALUE);
        boolean bool1 = original.chooseBoolean();
        boolean bool2 = original.chooseBoolean();
        String chosenItem = original.chooseFrom(palette);
        String singletonItem = original.chooseFrom(List.of("only"));
        BigDecimal decimal = original.chooseBigDecimal(-100_000L, 100_000L, 2);
        BigDecimal singletonDecimal = original.chooseBigDecimal(250L, 250L, 2);
        String randomStr = original.chooseString(16);
        String emptyStr = original.chooseString(0);

        assertThat(boundedInt).isBetween(-50, 50);
        assertThat(singletonInt).isEqualTo(42);
        assertThat(chosenItem).isIn(palette);
        assertThat(singletonItem).isEqualTo("only");
        assertThat(decimal.scale()).isEqualTo(2);
        assertThat(decimal).isBetween(new BigDecimal("-1000.00"), new BigDecimal("1000.00"));
        assertThat(singletonDecimal.scale()).isEqualTo(2);
        assertThat(singletonDecimal).isEqualByComparingTo(new BigDecimal("2.50"));
        assertThat(randomStr).isNotNull();
        assertThat(randomStr.length()).isLessThanOrEqualTo(16);
        assertThat(emptyStr).isEmpty();

        assertThat(original.choicesConsumed()).isPositive();
        long[] originalChoices = original.consumedChoices();
        assertThat(originalChoices).hasSize(original.choicesConsumed());
        for (long c : originalChoices) {
            assertThat(c).isGreaterThanOrEqualTo(0L);
        }

        String token = original.encodeToken();
        assertThat(token)
                .startsWith("vw1_")
                .matches("^vw1_[A-Za-z0-9_-]*$");

        ChoiceTape decoded = ChoiceTape.decodeToken(token);
        assertThat(decoded.chooseInt(-50, 50)).isEqualTo(boundedInt);
        assertThat(decoded.chooseInt(42, 42)).isEqualTo(42);
        assertThat(decoded.chooseInt(Integer.MIN_VALUE, Integer.MAX_VALUE)).isEqualTo(fullRangeInt1);
        assertThat(decoded.chooseInt(Integer.MIN_VALUE, Integer.MAX_VALUE)).isEqualTo(fullRangeInt2);
        assertThat(decoded.chooseBoolean()).isEqualTo(bool1);
        assertThat(decoded.chooseBoolean()).isEqualTo(bool2);
        assertThat(decoded.chooseFrom(palette)).isEqualTo(chosenItem);
        assertThat(decoded.chooseFrom(List.of("only"))).isEqualTo(singletonItem);
        assertThat(decoded.chooseBigDecimal(-100_000L, 100_000L, 2)).isEqualTo(decimal);
        assertThat(decoded.chooseBigDecimal(250L, 250L, 2)).isEqualTo(singletonDecimal);
        assertThat(decoded.chooseString(16)).isEqualTo(randomStr);
        assertThat(decoded.chooseString(0)).isEqualTo(emptyStr);

        assertThat(decoded.choicesConsumed()).isEqualTo(original.choicesConsumed());
        assertThat(decoded.consumedChoices()).containsExactly(originalChoices);
        assertThat(decoded.encodeToken()).isEqualTo(token);

        // Explicit ChoiceTape.of(...) round-trip and full 32-bit int span without overflow
        ChoiceTape fixed = ChoiceTape.of(0L, 1L, Integer.MAX_VALUE, (1L << 32) - 1L);
        int f0 = fixed.chooseInt(Integer.MIN_VALUE, Integer.MAX_VALUE);
        int f1 = fixed.chooseInt(Integer.MIN_VALUE, Integer.MAX_VALUE);
        int f2 = fixed.chooseInt(Integer.MIN_VALUE, Integer.MAX_VALUE);
        int f3 = fixed.chooseInt(Integer.MIN_VALUE, Integer.MAX_VALUE);
        String fixedToken = fixed.encodeToken();
        assertThat(fixedToken).startsWith("vw1_");

        ChoiceTape fixedDecoded = ChoiceTape.decodeToken(fixedToken);
        assertThat(fixedDecoded.chooseInt(Integer.MIN_VALUE, Integer.MAX_VALUE)).isEqualTo(f0);
        assertThat(fixedDecoded.chooseInt(Integer.MIN_VALUE, Integer.MAX_VALUE)).isEqualTo(f1);
        assertThat(fixedDecoded.chooseInt(Integer.MIN_VALUE, Integer.MAX_VALUE)).isEqualTo(f2);
        assertThat(fixedDecoded.chooseInt(Integer.MIN_VALUE, Integer.MAX_VALUE)).isEqualTo(f3);
        assertThat(fixedDecoded.consumedChoices()).containsExactly(fixed.consumedChoices());
    }

    @Test
    void choiceTapeRejectsInvalidBoundsAndCorruptedTokens() {
        ChoiceTape tape = ChoiceTape.random(new Random(7L), 64);

        assertThatThrownBy(() -> tape.chooseInt(5, 2))
                .as("chooseInt with min > max must throw IllegalArgumentException")
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> tape.chooseFrom(List.of()))
                .as("chooseFrom on empty list must throw IllegalArgumentException")
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> tape.chooseFrom(null))
                .as("chooseFrom on null list must throw IllegalArgumentException")
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> tape.chooseBigDecimal(100L, 50L, 2))
                .as("chooseBigDecimal with min > max must throw IllegalArgumentException")
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> tape.chooseString(-1))
                .as("chooseString with negative maxLength must throw IllegalArgumentException")
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> ChoiceTape.of(-1L))
                .as("ChoiceTape.of with negative choice must throw IllegalArgumentException")
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> ChoiceTape.of(0L, -42L))
                .as("ChoiceTape.of with any negative choice must throw IllegalArgumentException")
                .isInstanceOf(IllegalArgumentException.class);

        assertThatThrownBy(() -> ChoiceTape.decodeToken(null))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> ChoiceTape.decodeToken(""))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> ChoiceTape.decodeToken("vw2_AAAA"))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> ChoiceTape.decodeToken("vw1_@@invalid@@"))
                .isInstanceOf(IllegalArgumentException.class);

        // Truncated byte slice of a real multi-choice token
        ChoiceTape src = ChoiceTape.of(1_000_000_000L, 2_000_000_000L, 3_000_000_000L);
        src.chooseInt(0, Integer.MAX_VALUE);
        src.chooseInt(0, Integer.MAX_VALUE);
        src.chooseInt(0, Integer.MAX_VALUE);
        String validToken = src.encodeToken();
        byte[] rawBytes = Base64.getUrlDecoder().decode(validToken.substring("vw1_".length()));
        assertThat(rawBytes.length).isGreaterThan(1);

        byte[] truncatedSlice = Arrays.copyOf(rawBytes, rawBytes.length - 1);
        String truncatedToken =
                "vw1_" + Base64.getUrlEncoder().withoutPadding().encodeToString(truncatedSlice);
        assertThatThrownBy(() -> ChoiceTape.decodeToken(truncatedToken))
                .as("Truncated binary byte slice must be rejected with IllegalArgumentException")
                .isInstanceOf(IllegalArgumentException.class);

        String singleHighBitByteToken =
                "vw1_" + Base64.getUrlEncoder().withoutPadding().encodeToString(new byte[] {(byte) 0xFF});
        assertThatThrownBy(() -> ChoiceTape.decodeToken(singleHighBitByteToken))
                .as("Truncated 1-byte varint/header payload must be rejected with IllegalArgumentException")
                .isInstanceOf(IllegalArgumentException.class);
    }

    // =========================================================================
    // 3 & 4. REQ-V2-BLD-002 & ADV-V2-BLD-02: Tier-2 PropertyExplorer
    // =========================================================================

    enum WalletCurrency {
        USD,
        EUR,
        GBP
    }

    record WalletState(
            BigDecimal balance,
            int opsCount,
            String lastMemo,
            WalletCurrency currency,
            boolean closed) {}

    @VerifiedWorkflow(name = "ValidUnboundedWalletSpec")
    static class ValidUnboundedWalletSpec {

        @InitialState
        public WalletState initial() {
            return new WalletState(BigDecimal.ZERO.setScale(2), 0, "", WalletCurrency.USD, false);
        }

        @Action(name = "deposit")
        public StepResult<WalletState, Effect> deposit(
                WalletState s,
                @Arbitrary(min = 1, max = 100_000, scale = 2) BigDecimal amount,
                @Arbitrary(maxLength = 16) String memo,
                WalletCurrency currency) {
            if (s.closed() || amount.signum() <= 0) {
                return StepResult.disabled();
            }
            return StepResult.of(
                    new WalletState(
                            s.balance().add(amount),
                            s.opsCount() + 1,
                            memo,
                            currency,
                            false),
                    "deposit");
        }

        @Action(name = "withdraw")
        public StepResult<WalletState, Effect> withdraw(
                WalletState s,
                @Arbitrary(min = 1, max = 50_000, scale = 2) BigDecimal amount,
                @Range(min = 1, max = 5) int feeUnits) {
            if (s.closed() || amount.signum() <= 0 || s.balance().compareTo(amount) < 0) {
                return StepResult.disabled();
            }
            return StepResult.of(
                    new WalletState(
                            s.balance().subtract(amount),
                            s.opsCount() + 1,
                            s.lastMemo(),
                            s.currency(),
                            false),
                    "withdraw feeUnits=" + feeUnits);
        }

        @Action(name = "close", idempotent = true)
        public StepResult<WalletState, Effect> close(WalletState s) {
            if (s.closed()) {
                return StepResult.noOp(s, "already closed");
            }
            return StepResult.of(
                    new WalletState(s.balance(), s.opsCount() + 1, s.lastMemo(), s.currency(), true),
                    "closed");
        }

        @Invariant("nonNegativeBalance")
        public boolean nonNegativeBalance(WalletState s) {
            return s.balance().signum() >= 0;
        }

        @Invariant("memoLengthBounded")
        public boolean memoLengthBounded(WalletState s) {
            return s.lastMemo() != null && s.lastMemo().length() <= 16;
        }

        @StepInvariant("opsNeverDecrease")
        public boolean opsNeverDecrease(WalletState prev, WalletState next) {
            return next.opsCount() >= prev.opsCount();
        }

        @Absorbing("closedIsAbsorbing")
        public boolean closedIsAbsorbing(WalletState s) {
            return s.closed();
        }
    }

    @Test
    void propertyExplorerPassesValidUnboundedSpec() {
        PropertyOptions options = new PropertyOptions(60, 25, 42L, true, 200);
        PropertyReport<WalletState> report = PropertyExplorer.explore(new ValidUnboundedWalletSpec(), options);

        assertThat(report.passed()).isTrue();
        assertThat(report.workflowName()).isEqualTo("ValidUnboundedWalletSpec");
        assertThat(report.trialsExecuted()).isEqualTo(options.trials());
        assertThat(report.totalStepsExecuted()).isPositive();
        assertThat(report.failure()).isNull();
        assertThat(report.replayToken()).isNull();
        assertThat(report.originalFailingSteps()).isZero();
        assertThat(report.shrunkFailingSteps()).isZero();
        assertThatCode(report::assertPassed).doesNotThrowAnyException();
    }

    record SimpleLedgerState(BigDecimal balance, int version, boolean terminal) {}

    @VerifiedWorkflow(name = "Step0InvariantBugSpec")
    static class Step0InvariantBugSpec {
        @InitialState
        public SimpleLedgerState initial() {
            return new SimpleLedgerState(new BigDecimal("-5.00"), 0, false);
        }

        @Action(name = "noop")
        public StepResult<SimpleLedgerState, Effect> noop(SimpleLedgerState s) {
            return StepResult.noOp(s, "noop");
        }

        @Invariant("nonNegativeAtInit")
        public boolean nonNegativeAtInit(SimpleLedgerState s) {
            return s.balance().signum() >= 0;
        }
    }

    @VerifiedWorkflow(name = "StepNInvariantBugSpec")
    static class StepNInvariantBugSpec {
        @InitialState
        public SimpleLedgerState initial() {
            return new SimpleLedgerState(new BigDecimal("10.00"), 0, false);
        }

        @Action(name = "unsafeDebit")
        public StepResult<SimpleLedgerState, Effect> unsafeDebit(
                SimpleLedgerState s,
                @Arbitrary(min = 100, max = 50_000, scale = 2) BigDecimal amount) {
            return StepResult.of(
                    new SimpleLedgerState(s.balance().subtract(amount), s.version() + 1, false),
                    "unsafeDebit");
        }

        @Invariant("balanceNonNegative")
        public boolean balanceNonNegative(SimpleLedgerState s) {
            return s.balance().signum() >= 0;
        }
    }

    @VerifiedWorkflow(name = "StepInvariantBugSpec")
    static class StepInvariantBugSpec {
        @InitialState
        public SimpleLedgerState initial() {
            return new SimpleLedgerState(BigDecimal.ZERO.setScale(2), 10, false);
        }

        @Action(name = "regressVersion")
        public StepResult<SimpleLedgerState, Effect> regressVersion(
                SimpleLedgerState s,
                @Arbitrary(maxLength = 8) String note) {
            return StepResult.of(
                    new SimpleLedgerState(s.balance(), s.version() - 1, false),
                    "regress:" + note);
        }

        @StepInvariant("versionNeverDecreases")
        public boolean versionNeverDecreases(SimpleLedgerState prev, SimpleLedgerState next) {
            return next.version() >= prev.version();
        }
    }

    @VerifiedWorkflow(name = "AbsorbingBugSpec")
    static class AbsorbingBugSpec {
        @InitialState
        public SimpleLedgerState initial() {
            return new SimpleLedgerState(BigDecimal.ZERO.setScale(2), 0, true);
        }

        @Action(name = "mutateTerminal")
        public StepResult<SimpleLedgerState, Effect> mutateTerminal(
                SimpleLedgerState s,
                @Arbitrary(min = 1, max = 10_000, scale = 2) BigDecimal delta) {
            return StepResult.of(
                    new SimpleLedgerState(s.balance().add(delta), s.version() + 1, false),
                    "broke-absorbing");
        }

        @Absorbing("terminalMustStayFixed")
        public boolean terminalMustStayFixed(SimpleLedgerState s) {
            return s.terminal();
        }
    }

    @VerifiedWorkflow(name = "IdempotenceBugSpec")
    static class IdempotenceBugSpec {
        @InitialState
        public SimpleLedgerState initial() {
            return new SimpleLedgerState(BigDecimal.ZERO.setScale(2), 0, false);
        }

        @Action(name = "applyCredit", idempotent = true)
        public StepResult<SimpleLedgerState, Effect> applyCredit(
                SimpleLedgerState s,
                @Arbitrary(min = 1, max = 5_000, scale = 2) BigDecimal amount) {
            // Bug: unconditionally adds amount on every invocation instead of being idempotent
            return StepResult.of(
                    new SimpleLedgerState(s.balance().add(amount), s.version() + 1, false),
                    "credit");
        }
    }

    @Test
    void propertyExplorerCatchesAllFourSafetyViolationKinds() {
        PropertyOptions opts = new PropertyOptions(50, 15, 77L, true, 100);

        // (a1) @Invariant failure at initial state (step 0)
        PropertyReport<SimpleLedgerState> step0Report =
                PropertyExplorer.explore(new Step0InvariantBugSpec(), opts);
        assertThat(step0Report.passed()).isFalse();
        assertThat(step0Report.failure()).isNotNull();
        assertThat(step0Report.failure().kind()).isEqualTo(Violation.Kind.INVARIANT);
        assertThat(step0Report.failure().propertyName()).isEqualTo("nonNegativeAtInit");
        assertThat(step0Report.originalFailingSteps()).isZero();
        assertThat(step0Report.shrunkFailingSteps()).isZero();

        // (a2) @Invariant failure at step > 0
        PropertyReport<SimpleLedgerState> stepNReport =
                PropertyExplorer.explore(new StepNInvariantBugSpec(), opts);
        assertThat(stepNReport.passed()).isFalse();
        assertThat(stepNReport.failure()).isNotNull();
        assertThat(stepNReport.failure().kind()).isEqualTo(Violation.Kind.INVARIANT);
        assertThat(stepNReport.failure().propertyName()).isEqualTo("balanceNonNegative");
        assertThat(stepNReport.originalFailingSteps()).isPositive();
        assertThat(stepNReport.replayToken()).isNotNull().startsWith("vw1_");

        // (b) @StepInvariant failure
        PropertyReport<SimpleLedgerState> stepInvReport =
                PropertyExplorer.explore(new StepInvariantBugSpec(), opts);
        assertThat(stepInvReport.passed()).isFalse();
        assertThat(stepInvReport.failure()).isNotNull();
        assertThat(stepInvReport.failure().kind()).isEqualTo(Violation.Kind.STEP_INVARIANT);
        assertThat(stepInvReport.failure().propertyName()).isEqualTo("versionNeverDecreases");

        // (c) @Absorbing failure
        PropertyReport<SimpleLedgerState> absorbingReport =
                PropertyExplorer.explore(new AbsorbingBugSpec(), opts);
        assertThat(absorbingReport.passed()).isFalse();
        assertThat(absorbingReport.failure()).isNotNull();
        assertThat(absorbingReport.failure().kind()).isEqualTo(Violation.Kind.ABSORBING);
        assertThat(absorbingReport.failure().propertyName()).isEqualTo("terminalMustStayFixed");

        // (d) @Action(idempotent = true) failure
        PropertyReport<SimpleLedgerState> idempReport =
                PropertyExplorer.explore(new IdempotenceBugSpec(), opts);
        assertThat(idempReport.passed()).isFalse();
        assertThat(idempReport.failure()).isNotNull();
        assertThat(idempReport.failure().kind()).isEqualTo(Violation.Kind.IDEMPOTENCE);
        assertThat(idempReport.failure().propertyName()).isEqualTo("applyCredit");

        // Invalid PropertyOptions rejected with IllegalArgumentException
        assertThatThrownBy(() -> PropertyExplorer.explore(
                new ValidUnboundedWalletSpec(), new PropertyOptions(0, 10, 1L, true, 10)))
                .as("trials == 0 must be rejected")
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> PropertyExplorer.explore(
                new ValidUnboundedWalletSpec(), new PropertyOptions(-5, 10, 1L, true, 10)))
                .as("trials < 0 must be rejected")
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> PropertyExplorer.explore(
                new ValidUnboundedWalletSpec(), new PropertyOptions(10, -1, 1L, true, 10)))
                .as("maxStepsPerTrial < 0 must be rejected")
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> PropertyExplorer.explore(
                new ValidUnboundedWalletSpec(), new PropertyOptions(10, 10, 1L, true, -1)))
                .as("maxShrinkIterations < 0 must be rejected")
                .isInstanceOf(IllegalArgumentException.class);
    }

    // =========================================================================
    // 5 & 6. REQ-V2-BLD-003 & ADV-V2-BLD-02: Deep-Bug Shrinking & Replay
    // =========================================================================

    record DeepShrinkState(int noise, boolean armed, BigDecimal balance) {}

    /**
     * Adversarial shrinking fixture:
     * - 6 zero-arg distractor actions increment harmless {@code noise}.
     * - A genuine 2-step bug: {@code arm(key=5)} followed by {@code trigger(gate=3, amount>=10.00)}
     *   drives {@code balance < 0}, violating {@code @Invariant("nonNegativeBalance")}.
     * - Expected random discovery depth is ~35–45 steps (well above >= 8), while the minimal
     *   shrunk counterexample is 2 steps ({@code <= 4}).
     */
    @VerifiedWorkflow(name = "DeepShrinkBugSpec")
    static class DeepShrinkBugSpec {

        @InitialState
        public DeepShrinkState initial() {
            return new DeepShrinkState(0, false, BigDecimal.ZERO.setScale(2));
        }

        @Action(name = "distract1")
        public StepResult<DeepShrinkState, Effect> distract1(DeepShrinkState s) {
            return StepResult.of(new DeepShrinkState(s.noise() + 1, s.armed(), s.balance()), "d1");
        }

        @Action(name = "distract2")
        public StepResult<DeepShrinkState, Effect> distract2(DeepShrinkState s) {
            return StepResult.of(new DeepShrinkState(s.noise() + 1, s.armed(), s.balance()), "d2");
        }

        @Action(name = "distract3")
        public StepResult<DeepShrinkState, Effect> distract3(DeepShrinkState s) {
            return StepResult.of(new DeepShrinkState(s.noise() + 1, s.armed(), s.balance()), "d3");
        }

        @Action(name = "distract4")
        public StepResult<DeepShrinkState, Effect> distract4(DeepShrinkState s) {
            return StepResult.of(new DeepShrinkState(s.noise() + 1, s.armed(), s.balance()), "d4");
        }

        @Action(name = "distract5")
        public StepResult<DeepShrinkState, Effect> distract5(DeepShrinkState s) {
            return StepResult.of(new DeepShrinkState(s.noise() + 1, s.armed(), s.balance()), "d5");
        }

        @Action(name = "distract6")
        public StepResult<DeepShrinkState, Effect> distract6(DeepShrinkState s) {
            return StepResult.of(new DeepShrinkState(s.noise() + 1, s.armed(), s.balance()), "d6");
        }

        @Action(name = "arm")
        public StepResult<DeepShrinkState, Effect> arm(
                DeepShrinkState s,
                @Range(min = 0, max = 7) int key) {
            if (s.armed()) {
                return StepResult.disabled();
            }
            if (key == 5) {
                return StepResult.of(new DeepShrinkState(s.noise(), true, s.balance()), "armed");
            }
            return StepResult.of(new DeepShrinkState(s.noise() + 1, false, s.balance()), "arm-miss");
        }

        @Action(name = "trigger")
        public StepResult<DeepShrinkState, Effect> trigger(
                DeepShrinkState s,
                @Range(min = 0, max = 5) int gate,
                @Arbitrary(min = 1, max = 10_000, scale = 2) BigDecimal amount) {
            if (!s.armed()) {
                return StepResult.disabled();
            }
            if (gate == 3 && amount.compareTo(new BigDecimal("10.00")) >= 0) {
                return StepResult.of(
                        new DeepShrinkState(s.noise(), true, s.balance().subtract(amount)),
                        "over-refund");
            }
            return StepResult.of(new DeepShrinkState(s.noise() + 1, true, s.balance()), "trigger-safe");
        }

        @Invariant("nonNegativeBalance")
        public boolean nonNegativeBalance(DeepShrinkState s) {
            return s.balance().signum() >= 0;
        }
    }

    @Test
    void propertyExplorerShrinksDeepBugAndReplaysDeterministically() {
        PropertyOptions options = new PropertyOptions(300, 70, 42L, true, 1000);
        PropertyReport<DeepShrinkState> report = PropertyExplorer.explore(new DeepShrinkBugSpec(), options);

        assertThat(report.passed()).isFalse();
        assertThat(report.failure()).isNotNull();
        assertThat(report.failure().kind()).isEqualTo(Violation.Kind.INVARIANT);
        assertThat(report.failure().propertyName()).isEqualTo("nonNegativeBalance");
        assertThat(report.originalFailingSteps())
                .as("Initial discovery must occur deep enough (>= 8 steps) to exercise shrinking")
                .isGreaterThanOrEqualTo(8);
        assertThat(report.shrunkFailingSteps())
                .as("Shrinking must strictly reduce failing step count")
                .isLessThan(report.originalFailingSteps())
                .isLessThanOrEqualTo(4)
                .isGreaterThanOrEqualTo(2);
        assertThat(report.failure().prefix()).isNotNull();
        assertThat(report.failure().prefix().steps()).hasSize(report.shrunkFailingSteps());
        assertThat(report.replayToken()).isNotNull().startsWith("vw1_");

        // 3 consecutive replays must reproduce the exact same failure & step count
        for (int attempt = 1; attempt <= 3; attempt++) {
            PropertyReport<DeepShrinkState> replayed =
                    PropertyExplorer.replay(new DeepShrinkBugSpec(), report.replayToken());
            assertThat(replayed.passed()).as("Replay #%d must fail", attempt).isFalse();
            assertThat(replayed.failure()).isNotNull();
            assertThat(replayed.failure().kind()).isEqualTo(report.failure().kind());
            assertThat(replayed.failure().propertyName()).isEqualTo(report.failure().propertyName());
            assertThat(replayed.failure().prefix()).isNotNull();
            assertThat(replayed.failure().prefix().steps()).hasSize(report.shrunkFailingSteps());
            assertThat(replayed.failure().prefix().finalState())
                    .isEqualTo(report.failure().prefix().finalState());
        }
    }

    @Test
    void propertyExplorerRespectsShrinkFlagAndRejectsBadReplayToken() {
        PropertyOptions noShrink = new PropertyOptions(300, 70, 42L, false, 1000);
        PropertyReport<DeepShrinkState> report = PropertyExplorer.explore(new DeepShrinkBugSpec(), noShrink);

        assertThat(report.passed()).isFalse();
        assertThat(report.failure()).isNotNull();
        assertThat(report.failure().kind()).isEqualTo(Violation.Kind.INVARIANT);
        assertThat(report.failure().propertyName()).isEqualTo("nonNegativeBalance");
        assertThat(report.originalFailingSteps()).isGreaterThanOrEqualTo(8);
        assertThat(report.shrunkFailingSteps())
                .as("shrinkOnFailure=false must not shrink the failing trace")
                .isEqualTo(report.originalFailingSteps());
        assertThat(report.replayToken()).isNotNull().startsWith("vw1_");

        // Unshrunk token still replays cleanly and reproduces exact step count
        PropertyReport<DeepShrinkState> replayed =
                PropertyExplorer.replay(new DeepShrinkBugSpec(), report.replayToken());
        assertThat(replayed.passed()).isFalse();
        assertThat(replayed.failure()).isNotNull();
        assertThat(replayed.failure().kind()).isEqualTo(Violation.Kind.INVARIANT);
        assertThat(replayed.failure().propertyName()).isEqualTo("nonNegativeBalance");
        assertThat(replayed.failure().prefix().steps()).hasSize(report.originalFailingSteps());

        // Bad replay tokens must throw IllegalArgumentException
        assertThatThrownBy(() -> PropertyExplorer.replay(new DeepShrinkBugSpec(), "vw1_corrupt"))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> PropertyExplorer.replay(new DeepShrinkBugSpec(), "vw2_AAAA"))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> PropertyExplorer.replay(new DeepShrinkBugSpec(), null))
                .isInstanceOf(IllegalArgumentException.class);

        // assertPassed() on failing PropertyReport must throw AssertionError containing replayToken
        assertThatThrownBy(report::assertPassed)
                .isInstanceOf(AssertionError.class)
                .hasMessageContaining(report.replayToken());
    }

    // =========================================================================
    // 7 & 8. REQ-V2-BLD-004 & ADV-V2-BLD-03: DeadEffectAuditor
    // =========================================================================

    record EffectAuditState(int step) {}

    public sealed interface ThreeEffect extends Effect
            permits ThreeEffect.EmitA, ThreeEffect.EmitB, ThreeEffect.EmitC {
        record EmitA() implements ThreeEffect {}
        record EmitB() implements ThreeEffect {}
        record EmitC() implements ThreeEffect {}
    }

    @VerifiedWorkflow(name = "AllEffectsEmittedSpec")
    static class AllEffectsEmittedSpec {
        @InitialState
        public EffectAuditState initial() {
            return new EffectAuditState(0);
        }

        @Action(name = "emitA")
        public StepResult<EffectAuditState, ThreeEffect> emitA(EffectAuditState s) {
            return s.step() == 0
                    ? StepResult.of(new EffectAuditState(1), new ThreeEffect.EmitA(), "a")
                    : StepResult.disabled();
        }

        @Action(name = "emitB")
        public StepResult<EffectAuditState, ThreeEffect> emitB(EffectAuditState s) {
            return s.step() == 1
                    ? StepResult.of(new EffectAuditState(2), new ThreeEffect.EmitB(), "b")
                    : StepResult.disabled();
        }

        @Action(name = "emitC")
        public StepResult<EffectAuditState, ThreeEffect> emitC(EffectAuditState s) {
            return s.step() == 2
                    ? StepResult.of(new EffectAuditState(3), new ThreeEffect.EmitC(), "c")
                    : StepResult.disabled();
        }
    }

    public interface OpenEffect extends Effect {
        record OpenA() implements OpenEffect {}
        record OpenB() implements OpenEffect {}
    }

    @VerifiedWorkflow(name = "OpenEffectSpec")
    static class OpenEffectSpec {
        @InitialState
        public EffectAuditState initial() {
            return new EffectAuditState(0);
        }

        @Action(name = "emitOpenA")
        public StepResult<EffectAuditState, OpenEffect> emitOpenA(EffectAuditState s) {
            return s.step() == 0
                    ? StepResult.of(new EffectAuditState(1), new OpenEffect.OpenA(), "open-a")
                    : StepResult.disabled();
        }
    }

    @Test
    void deadEffectAuditorPassesWhenAllSealedSubtypesEmitted() {
        VerificationOptions options = VerificationOptions.defaults().withCheckDeadEffects(true);

        VerificationReport<EffectAuditState> allEmittedReport =
                JavaModelChecker.verify(new AllEffectsEmittedSpec(), options);
        assertThat(allEmittedReport.passed()).isTrue();
        assertThat(allEmittedReport.violations()).isEmpty();
        assertThat(allEmittedReport.emittedEffectTypes())
                .hasSize(3)
                .containsExactlyInAnyOrder(
                        ThreeEffect.EmitA.class,
                        ThreeEffect.EmitB.class,
                        ThreeEffect.EmitC.class);
        assertThat(allEmittedReport.deadEffectTypes()).isEmpty();

        DeadEffectAuditor.AuditResult directAudit =
                DeadEffectAuditor.audit(new AllEffectsEmittedSpec(), allEmittedReport.graph());
        assertThat(directAudit.declaredLeafEffects())
                .containsExactlyInAnyOrder(
                        ThreeEffect.EmitA.class,
                        ThreeEffect.EmitB.class,
                        ThreeEffect.EmitC.class);
        assertThat(directAudit.emittedEffects())
                .containsExactlyInAnyOrder(
                        ThreeEffect.EmitA.class,
                        ThreeEffect.EmitB.class,
                        ThreeEffect.EmitC.class);
        assertThat(directAudit.deadEffects()).isEmpty();
        assertThat(directAudit.violations()).isEmpty();

        // Non-sealed OpenEffect must produce zero false positives
        VerificationReport<EffectAuditState> openReport =
                JavaModelChecker.verify(new OpenEffectSpec(), options);
        assertThat(openReport.passed()).isTrue();
        assertThat(openReport.violations()).isEmpty();
        assertThat(openReport.deadEffectTypes()).isEmpty();
        assertThat(openReport.emittedEffectTypes()).containsExactly(OpenEffect.OpenA.class);
    }

    public sealed interface PartialEffect extends Effect
            permits PartialEffect.EmitA, PartialEffect.EmitB, PartialEffect.EmitNever {
        record EmitA() implements PartialEffect {}
        record EmitB() implements PartialEffect {}
        record EmitNever() implements PartialEffect {}
    }

    @VerifiedWorkflow(name = "DeadEffectSpec")
    static class DeadEffectSpec {
        @InitialState
        public EffectAuditState initial() {
            return new EffectAuditState(0);
        }

        @Action(name = "emitA")
        public StepResult<EffectAuditState, PartialEffect> emitA(EffectAuditState s) {
            return s.step() == 0
                    ? StepResult.of(new EffectAuditState(1), new PartialEffect.EmitA(), "a")
                    : StepResult.disabled();
        }

        @Action(name = "emitB")
        public StepResult<EffectAuditState, PartialEffect> emitB(EffectAuditState s) {
            return s.step() == 1
                    ? StepResult.of(new EffectAuditState(2), new PartialEffect.EmitB(), "b")
                    : StepResult.disabled();
        }

        @Action(name = "unreachableNever")
        public StepResult<EffectAuditState, PartialEffect> unreachableNever(EffectAuditState s) {
            return s.step() == 999
                    ? StepResult.of(new EffectAuditState(1000), new PartialEffect.EmitNever(), "never")
                    : StepResult.disabled();
        }
    }

    public sealed interface RootNestedEffect extends Effect
            permits RootNestedEffect.SubNestedEffect, RootNestedEffect.LeafA {
        record LeafA() implements RootNestedEffect {}

        sealed interface SubNestedEffect extends RootNestedEffect
                permits SubNestedEffect.LeafB, SubNestedEffect.LeafC {
            record LeafB() implements SubNestedEffect {}
            record LeafC() implements SubNestedEffect {}
        }
    }

    @VerifiedWorkflow(name = "NestedSealedDeadEffectSpec")
    static class NestedSealedDeadEffectSpec {
        @InitialState
        public EffectAuditState initial() {
            return new EffectAuditState(0);
        }

        @Action(name = "emitLeafA")
        public StepResult<EffectAuditState, RootNestedEffect> emitLeafA(EffectAuditState s) {
            return s.step() == 0
                    ? StepResult.of(new EffectAuditState(1), new RootNestedEffect.LeafA(), "leafA")
                    : StepResult.disabled();
        }

        @Action(name = "emitLeafB")
        public StepResult<EffectAuditState, RootNestedEffect> emitLeafB(EffectAuditState s) {
            return s.step() == 1
                    ? StepResult.of(
                            new EffectAuditState(2),
                            new RootNestedEffect.SubNestedEffect.LeafB(),
                            "leafB")
                    : StepResult.disabled();
        }
    }

    @Test
    void deadEffectAuditorCatchesUnemittedSealedAndNestedSubtypes() {
        // 1-level sealed hierarchy with 1 unemitted subtype (EmitNever)
        VerificationReport<EffectAuditState> enabledReport = JavaModelChecker.verify(
                new DeadEffectSpec(),
                VerificationOptions.defaults().withCheckDeadEffects(true));
        assertThat(enabledReport.passed()).isFalse();
        assertThat(enabledReport.violations())
                .anySatisfy(v -> {
                    assertThat(v.kind()).isEqualTo(Violation.Kind.DEAD_EFFECT);
                    assertThat(v.propertyName() + " " + v.message()).contains("EmitNever");
                });
        assertThat(enabledReport.deadEffectTypes())
                .containsExactly(PartialEffect.EmitNever.class);
        assertThat(enabledReport.emittedEffectTypes())
                .containsExactlyInAnyOrder(PartialEffect.EmitA.class, PartialEffect.EmitB.class);

        // Same spec passes when checkDeadEffects = false
        VerificationReport<EffectAuditState> disabledReport = JavaModelChecker.verify(
                new DeadEffectSpec(),
                VerificationOptions.defaults().withCheckDeadEffects(false));
        assertThat(disabledReport.passed()).isTrue();
        assertThat(disabledReport.violations()).isEmpty();

        // 2-level nested sealed hierarchy catches unemitted leaf LeafC (and does not flag SubNestedEffect)
        VerificationReport<EffectAuditState> nestedReport = JavaModelChecker.verify(
                new NestedSealedDeadEffectSpec(),
                VerificationOptions.defaults().withCheckDeadEffects(true));
        assertThat(nestedReport.passed()).isFalse();
        assertThat(nestedReport.violations())
                .anySatisfy(v -> {
                    assertThat(v.kind()).isEqualTo(Violation.Kind.DEAD_EFFECT);
                    assertThat(v.propertyName() + " " + v.message()).contains("LeafC");
                });
        assertThat(nestedReport.deadEffectTypes())
                .containsExactly(RootNestedEffect.SubNestedEffect.LeafC.class);
        assertThat(nestedReport.emittedEffectTypes())
                .containsExactlyInAnyOrder(
                        RootNestedEffect.LeafA.class,
                        RootNestedEffect.SubNestedEffect.LeafB.class);
    }

    // =========================================================================
    // 9. REQ-V2-BLD-005: Sealed Outcome<T, E> Algebra & EffectDispatcher
    // =========================================================================

    private static String describeOutcomeExhaustively(Outcome<String, Integer> outcome) {
        // Native Java 21 exhaustive pattern-matching switch with ZERO default branch
        return switch (outcome) {
            case Outcome.Succeeded<String, Integer>(var value) -> "OK:" + value;
            case Outcome.CleanFailure<String, Integer>(var error, var detail) ->
                    "CLEAN:" + error + ":" + detail;
            case Outcome.AmbiguousTimeout<String, Integer>(var detail, var appliedHint) ->
                    "AMBIGUOUS:" + detail + ":" + appliedHint;
            case Outcome.TransientFailure<String, Integer>(var detail, var cause) ->
                    "TRANSIENT:" + detail + ":" + (cause == null ? "none" : cause.getMessage());
        };
    }

    sealed interface DispatchEffect extends Effect
            permits DispatchEffect.Charge, DispatchEffect.Refund {
        record Charge(String txId, int cents) implements DispatchEffect {}
        record Refund(String txId) implements DispatchEffect {}
    }

    @Test
    void outcomeSealedAlgebraSupportsExhaustiveJava21Switch() {
        assertThat(Outcome.class.isSealed()).isTrue();
        assertThat(Outcome.class.getPermittedSubclasses()).hasSize(4);

        Outcome<String, Integer> succeeded = new Outcome.Succeeded<>("receipt-42");
        Outcome<String, Integer> cleanFailure = new Outcome.CleanFailure<>(400, "invalid-card");
        Outcome<String, Integer> ambiguousTimeout = new Outcome.AmbiguousTimeout<>("gateway-timeout", true);
        Outcome<String, Integer> transientFailure =
                new Outcome.TransientFailure<>("503-unavailable", new IllegalStateException("retry-later"));

        assertThat(describeOutcomeExhaustively(succeeded)).isEqualTo("OK:receipt-42");
        assertThat(describeOutcomeExhaustively(cleanFailure)).isEqualTo("CLEAN:400:invalid-card");
        assertThat(describeOutcomeExhaustively(ambiguousTimeout)).isEqualTo("AMBIGUOUS:gateway-timeout:true");
        assertThat(describeOutcomeExhaustively(transientFailure))
                .isEqualTo("TRANSIENT:503-unavailable:retry-later");

        // Exercise EffectDispatcher<E, R> using exhaustive Java 21 switch returning Outcome
        EffectDispatcher<DispatchEffect, Outcome<String, Integer>> dispatcher = effect -> switch (effect) {
            case DispatchEffect.Charge(var txId, var cents) -> cents > 0
                    ? new Outcome.Succeeded<>("charged:" + txId + ":" + cents)
                    : new Outcome.CleanFailure<>(422, "non-positive-amount");
            case DispatchEffect.Refund(var txId) -> new Outcome.AmbiguousTimeout<>("refund-pending:" + txId, false);
        };

        assertThat(describeOutcomeExhaustively(dispatcher.dispatch(new DispatchEffect.Charge("tx-1", 500))))
                .isEqualTo("OK:charged:tx-1:500");
        assertThat(describeOutcomeExhaustively(dispatcher.dispatch(new DispatchEffect.Charge("tx-2", 0))))
                .isEqualTo("CLEAN:422:non-positive-amount");
        assertThat(describeOutcomeExhaustively(dispatcher.dispatch(new DispatchEffect.Refund("tx-1"))))
                .isEqualTo("AMBIGUOUS:refund-pending:tx-1:false");
    }

    // =========================================================================
    // 10 & 11. REQ-V2-BLD-007 & ADV-V2-BLD-04: Parameterized PurityRules Builder
    // =========================================================================

    @Test
    void purityBuilderSupportsCustomForbidsAndWhitelist() {
        // Clean spec package passes custom forbids + whitelist
        assertThatCode(() -> PurityRules.forPackage(FIXTURES_ROOT + "custom_clean_spec")
                .forbidPackages(CUSTOM_FORBIDDEN_PKG)
                .allowAdditionalValueTypes(AllowedValue.class)
                .check())
                .doesNotThrowAnyException();

        // Spec referencing whitelisted AllowedValue inside custom forbidden package PASSES
        assertThatCode(() -> PurityRules.forPackage(FIXTURES_ROOT + "custom_whitelisted_value")
                .forbidPackages(CUSTOM_FORBIDDEN_PKG)
                .allowAdditionalValueTypes(AllowedValue.class)
                .check())
                .doesNotThrowAnyException();

        // Anti-vacuous control: without whitelisting AllowedValue, the same package FAILS
        assertThatThrownBy(() -> PurityRules.forPackage(FIXTURES_ROOT + "custom_whitelisted_value")
                .forbidPackages(CUSTOM_FORBIDDEN_PKG)
                .check())
                .as("Whitelisted value type must be rejected when allowAdditionalValueTypes is omitted")
                .isInstanceOf(AssertionError.class);

        // Legacy static API remains 100% backwards compatible
        assertThatCode(() -> PurityRules.assertVerifiedWorkflowPurity(FIXTURES_ROOT + "clean_spec"))
                .doesNotThrowAnyException();
    }

    @Test
    void purityBuilderForbidsCustomAndBasePackages() {
        // Non-whitelisted class inside custom forbidden package fails even when AllowedValue is whitelisted
        assertThatThrownBy(() -> PurityRules.forPackage(FIXTURES_ROOT + "custom_uses_forbidden")
                .forbidPackages(CUSTOM_FORBIDDEN_PKG)
                .allowAdditionalValueTypes(AllowedValue.class)
                .check())
                .as("Non-whitelisted class in custom forbidden package must fail with AssertionError")
                .isInstanceOf(AssertionError.class);

        // Base purity rules MUST still be enforced under custom builder runs:
        // (1) Instant.now() nondeterministic call
        assertThatThrownBy(() -> PurityRules.forPackage(FIXTURES_ROOT + "custom_base_impure_clock")
                .forbidPackages(CUSTOM_FORBIDDEN_PKG)
                .check())
                .as("Base nondeterministic call rule (Instant.now) must still fail under custom builder")
                .isInstanceOf(AssertionError.class);

        // (2) java.io.File forbidden base package
        assertThatThrownBy(() -> PurityRules.forPackage(FIXTURES_ROOT + "custom_base_impure_io")
                .forbidPackages(CUSTOM_FORBIDDEN_PKG)
                .check())
                .as("Base forbidden package rule (java.io.File) must still fail under custom builder")
                .isInstanceOf(AssertionError.class);

        // (3) Mutable non-final field in @VerifiedWorkflow
        assertThatThrownBy(() -> PurityRules.forPackage(FIXTURES_ROOT + "custom_base_mutable_field")
                .forbidPackages(CUSTOM_FORBIDDEN_PKG)
                .check())
                .as("Base statelessness rule (mutable field) must still fail under custom builder")
                .isInstanceOf(AssertionError.class);

        // Null / blank specPackage throws IllegalArgumentException
        assertThatThrownBy(() -> PurityRules.forPackage(null).check())
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> PurityRules.forPackage("").check())
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> PurityRules.forPackage("   ").check())
                .isInstanceOf(IllegalArgumentException.class);

        // Empty / non-existent package throws AssertionError
        assertThatThrownBy(() -> PurityRules.forPackage(
                FIXTURES_ROOT + "nonexistent_empty_v2_package_xyz")
                .forbidPackages(CUSTOM_FORBIDDEN_PKG)
                .check())
                .isInstanceOf(AssertionError.class);
    }
}
