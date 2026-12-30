package com.example.verified;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.example.verified.lock.FairLockSpec;
import com.example.verified.lock.FairLockSpec.LockHolder;
import com.example.verified.lock.FairLockSpec.LockState;
import com.example.verified.lock.WeakFairLockSpec;
import io.verifiedworkflow.core.annotation.Action;
import io.verifiedworkflow.core.annotation.Fairness;
import io.verifiedworkflow.core.engine.JavaModelChecker;
import io.verifiedworkflow.core.engine.TraceStep;
import io.verifiedworkflow.core.engine.VerificationReport;
import io.verifiedworkflow.core.engine.Violation;
import io.verifiedworkflow.core.purity.PurityRules;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;

/**
 * Phase 10 verification suite for {@link FairLockSpec} and {@link WeakFairLockSpec}
 * covering REQ-V2-EX-002 and GATE-V2-06.
 */
class FairLockVerificationTest {

    private static final Pattern SHA256_HEX = Pattern.compile("^[0-9a-f]{64}$");

    @Test
    void fairLockPassesUnderStrongFairnessWithMultipleInitialStates() throws Exception {
        Action acquireAAnn = FairLockSpec.class
                .getMethod("acquireA", LockState.class)
                .getAnnotation(Action.class);
        assertThat(acquireAAnn).isNotNull();
        assertThat(acquireAAnn.fairness()).isEqualTo(Fairness.STRONG);

        VerificationReport<LockState> report = JavaModelChecker.verify(new FairLockSpec());

        assertThat(report.passed())
                .as("FairLockSpec must pass under Fairness.STRONG: %s", report.violations())
                .isTrue();
        assertThat(report.violations()).isEmpty();
        assertThat(report.graph().initialStates().size())
                .as("FairLockSpec must define multiple initial states (>= 2)")
                .isGreaterThanOrEqualTo(2);
        assertThat(report.distinctStates()).isGreaterThanOrEqualTo(report.graph().initialStates().size());
        assertThat(report.graphFingerprint()).matches(SHA256_HEX);
        assertThatCode(report::assertPassed).doesNotThrowAnyException();

        assertThatCode(() -> PurityRules.assertVerifiedWorkflowPurity("com.example.verified.lock"))
                .as("com.example.verified.lock must satisfy PurityRules")
                .doesNotThrowAnyException();
    }

    @Test
    void sameLockContentionProtocolFailsUnderWeakFairness() throws Exception {
        Action acquireAAnn = WeakFairLockSpec.class
                .getMethod("acquireA", LockState.class)
                .getAnnotation(Action.class);
        assertThat(acquireAAnn).isNotNull();
        assertThat(acquireAAnn.fairness()).isEqualTo(Fairness.WEAK);

        VerificationReport<LockState> report = JavaModelChecker.verify(new WeakFairLockSpec());

        assertThat(report.passed())
                .as("WeakFairLockSpec must FAIL @AlwaysEventually due to ACTOR_A starvation")
                .isFalse();
        assertThat(report.graph().initialStates().size()).isGreaterThanOrEqualTo(2);
        assertThat(report.violations()).isNotEmpty();

        Violation recurrenceViolation = report.violations().stream()
                .filter(v -> v.kind() == Violation.Kind.ALWAYS_EVENTUALLY)
                .findFirst()
                .orElseThrow(() -> new AssertionError(
                        "Expected Violation.Kind.ALWAYS_EVENTUALLY, got: " + report.violations()));

        assertThat(recurrenceViolation.prefix()).isNotNull();
        assertThat(recurrenceViolation.cycle())
                .as("Starvation counterexample must include a non-empty lasso cycle")
                .isNotNull()
                .isNotEmpty();
        assertThat(recurrenceViolation.cycle())
                .as("Lasso cycle must demonstrate ACTOR_A starvation (holder != ACTOR_A throughout cycle)")
                .allSatisfy(step -> {
                    TraceStep<?> ts = step;
                    assertThat(ts.resultingState()).isInstanceOf(LockState.class);
                    LockState ls = (LockState) ts.resultingState();
                    assertThat(ls.holder()).isNotEqualTo(LockHolder.ACTOR_A);
                });

        assertThatThrownBy(report::assertPassed).isInstanceOf(AssertionError.class);
    }
}
