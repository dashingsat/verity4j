package com.example.verified;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.example.verified.ledger.LedgerRefundBuggySpec;
import com.example.verified.ledger.LedgerRefundSpec;
import com.example.verified.ledger.LedgerRefundSpec.LedgerState;
import io.verifiedworkflow.core.engine.Violation;
import io.verifiedworkflow.core.property.PropertyExplorer;
import io.verifiedworkflow.core.property.PropertyOptions;
import io.verifiedworkflow.core.property.PropertyReport;
import io.verifiedworkflow.core.purity.PurityRules;
import org.junit.jupiter.api.Test;

/**
 * Phase 10 Tier-2 property exploration, shrinking, and deterministic replay tests for
 * {@link LedgerRefundSpec} and {@link LedgerRefundBuggySpec} covering
 * REQ-V2-EX-003 and GATE-V2-07.
 */
class LedgerRefundPropertyTest {

    @Test
    void validLedgerRefundPassesPropertyExploration() {
        PropertyOptions defaults = PropertyOptions.defaults();
        PropertyReport<LedgerState> report =
                PropertyExplorer.explore(new LedgerRefundSpec(), defaults);

        assertThat(report.passed())
                .as("Valid LedgerRefundSpec must pass PropertyExplorer: %s", report.failure())
                .isTrue();
        assertThat(report.failure()).isNull();
        assertThat(report.replayToken()).isNull();
        assertThat(report.trialsExecuted()).isEqualTo(200);
        assertThat(report.totalStepsExecuted()).isGreaterThan(0);
        assertThatCode(report::assertPassed).doesNotThrowAnyException();

        assertThatCode(() -> PurityRules.assertVerifiedWorkflowPurity("com.example.verified.ledger"))
                .as("com.example.verified.ledger must satisfy PurityRules")
                .doesNotThrowAnyException();
    }

    @Test
    void buggyLedgerRefundCaughtShrunkAndReplayedDeterministically() {
        LedgerRefundBuggySpec buggySpec = new LedgerRefundBuggySpec();
        PropertyReport<LedgerState> report =
                PropertyExplorer.explore(buggySpec, PropertyOptions.defaults());

        assertThat(report.passed())
                .as("LedgerRefundBuggySpec must fail conservation-of-funds invariant")
                .isFalse();
        assertThat(report.failure()).isNotNull();
        assertThat(report.failure().kind()).isEqualTo(Violation.Kind.INVARIANT);
        assertThat(report.replayToken())
                .isNotNull()
                .startsWith("vw1_");
        assertThat(report.shrunkFailingSteps())
                .isGreaterThanOrEqualTo(1)
                .isLessThanOrEqualTo(report.originalFailingSteps())
                .isLessThanOrEqualTo(5);

        assertThatThrownBy(report::assertPassed)
                .isInstanceOf(AssertionError.class)
                .hasMessageContaining(report.replayToken());

        // 3 consecutive deterministic replays reproduce the exact same failure & shrunk step count
        for (int attempt = 1; attempt <= 3; attempt++) {
            PropertyReport<LedgerState> replayed =
                    PropertyExplorer.replay(new LedgerRefundBuggySpec(), report.replayToken());
            assertThat(replayed.passed())
                    .as("Replay attempt %d must fail", attempt)
                    .isFalse();
            assertThat(replayed.failure()).isNotNull();
            assertThat(replayed.failure().kind()).isEqualTo(report.failure().kind());
            assertThat(replayed.failure().propertyName())
                    .isEqualTo(report.failure().propertyName());
            assertThat(replayed.shrunkFailingSteps()).isEqualTo(report.shrunkFailingSteps());
            assertThat(replayed.failure().prefix().steps())
                    .hasSize(report.shrunkFailingSteps());
        }

        // Strict shrinking proof: verify a deterministic seed where originalFailingSteps > shrunkFailingSteps
        PropertyReport<LedgerState> strictShrinkReport = report;
        if (strictShrinkReport.shrunkFailingSteps() >= strictShrinkReport.originalFailingSteps()) {
            strictShrinkReport = null;
            for (long seed = 1L; seed <= 50L; seed++) {
                PropertyReport<LedgerState> candidate = PropertyExplorer.explore(
                        new LedgerRefundBuggySpec(),
                        PropertyOptions.defaults().withSeed(seed));
                if (!candidate.passed()
                        && candidate.failure() != null
                        && candidate.failure().kind() == Violation.Kind.INVARIANT
                        && candidate.shrunkFailingSteps() < candidate.originalFailingSteps()) {
                    strictShrinkReport = candidate;
                    break;
                }
            }
        }

        assertThat(strictShrinkReport)
                .as("Shrinking must strictly reduce counterexample length (shrunkFailingSteps < originalFailingSteps)")
                .isNotNull();
        assertThat(strictShrinkReport.shrunkFailingSteps())
                .isLessThan(strictShrinkReport.originalFailingSteps())
                .isLessThanOrEqualTo(5);
        assertThat(strictShrinkReport.replayToken()).startsWith("vw1_");

        PropertyReport<LedgerState> strictReplay =
                PropertyExplorer.replay(new LedgerRefundBuggySpec(), strictShrinkReport.replayToken());
        assertThat(strictReplay.passed()).isFalse();
        assertThat(strictReplay.failure().kind()).isEqualTo(Violation.Kind.INVARIANT);
        assertThat(strictReplay.shrunkFailingSteps())
                .isEqualTo(strictShrinkReport.shrunkFailingSteps());
    }
}
