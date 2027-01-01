package com.example.verified;

import static org.assertj.core.api.Assertions.assertThat;

import com.example.verified.lock.FairLockSpec;
import com.example.verified.lock.FairLockSpec.LockState;
import com.example.verified.spec.AgentActionSpec;
import com.example.verified.spec.AgentActionSystemSpec;
import com.example.verified.spec.ApprovalState;
import com.example.verified.spec.WorldState;
import io.verity4j.core.engine.JavaModelChecker;
import io.verity4j.core.engine.VerificationOptions;
import io.verity4j.core.engine.VerificationReport;
import org.junit.jupiter.api.Test;

/**
 * Phase 4 bit-for-bit {@code StateGraph.fingerprint()} parity regression suite (REQ-P4-001).
 *
 * <p>Baseline SHA-256 fingerprints were captured prior to the {@code MethodHandle} hot-path
 * optimization to guarantee zero behavioral or ordering drift across both {@code workers(1)}
 * and {@code workers(4)}.
 */
class FingerprintParityRegressionTest {

    private static final String AGENT_ACTION_BASELINE_FP =
            "4cc6611d616e98bc7a1df62e70b032539bae391e680095fef822cd666506fe94";

    private static final String AGENT_ACTION_SYSTEM_BASELINE_FP =
            "70fc1c4008960d87d53ac63ec11f98e3eb02524e4c38c904b6bdcd6dc5119da5";

    private static final String FAIR_LOCK_DEFAULT_BASELINE_FP =
            "b9c5ad4c07cfb2042fb1f53eff4a9711b8fecc92ea2c7c127e6db420da4f6fd0";

    private static final String FAIR_LOCK_SYMMETRY_BASELINE_FP =
            "b9c5ad4c07cfb2042fb1f53eff4a9711b8fecc92ea2c7c127e6db420da4f6fd0";

    @Test
    void agentActionSpecFingerprintMatchesBaselineForSerialAndParallelBfs() {
        for (int workers : new int[] {1, 4}) {
            VerificationReport<ApprovalState> report = JavaModelChecker.verify(
                    new AgentActionSpec(),
                    VerificationOptions.defaults().withWorkers(workers));

            assertThat(report.passed()).as("AgentActionSpec workers=%d", workers).isTrue();
            assertThat(report.distinctStates()).isEqualTo(146);
            assertThat(report.totalTransitions()).isEqualTo(2051);
            assertThat(report.graphFingerprint())
                    .as("AgentActionSpec StateGraph fingerprint must remain bit-for-bit identical (workers=%d)", workers)
                    .isEqualTo(AGENT_ACTION_BASELINE_FP);
        }
    }

    @Test
    void agentActionSystemSpecFingerprintMatchesBaselineForSerialAndParallelBfs() {
        for (int workers : new int[] {1, 4}) {
            VerificationReport<WorldState> report = JavaModelChecker.verify(
                    new AgentActionSystemSpec(),
                    VerificationOptions.defaults().withWorkers(workers));

            assertThat(report.passed()).as("AgentActionSystemSpec workers=%d", workers).isTrue();
            assertThat(report.distinctStates()).isEqualTo(170);
            assertThat(report.totalTransitions()).isEqualTo(2387);
            assertThat(report.graphFingerprint())
                    .as("AgentActionSystemSpec StateGraph fingerprint must remain bit-for-bit identical (workers=%d)", workers)
                    .isEqualTo(AGENT_ACTION_SYSTEM_BASELINE_FP);
        }
    }

    @Test
    void fairLockSpecFingerprintMatchesBaselineWithDefaultAndSymmetryOptions() {
        for (int workers : new int[] {1, 4}) {
            VerificationReport<LockState> defaultReport = JavaModelChecker.verify(
                    new FairLockSpec(),
                    VerificationOptions.defaults().withWorkers(workers));

            assertThat(defaultReport.passed()).as("FairLockSpec default workers=%d", workers).isTrue();
            assertThat(defaultReport.distinctStates()).isEqualTo(8);
            assertThat(defaultReport.totalTransitions()).isEqualTo(14);
            assertThat(defaultReport.graphFingerprint())
                    .as("FairLockSpec (default) fingerprint must remain bit-for-bit identical (workers=%d)", workers)
                    .isEqualTo(FAIR_LOCK_DEFAULT_BASELINE_FP);

            VerificationReport<LockState> symReport = JavaModelChecker.verify(
                    new FairLockSpec(),
                    VerificationOptions.defaults().withSymmetryReduction(true).withWorkers(workers));

            assertThat(symReport.passed()).as("FairLockSpec symmetry workers=%d", workers).isTrue();
            assertThat(symReport.distinctStates()).isEqualTo(8);
            assertThat(symReport.totalTransitions()).isEqualTo(14);
            assertThat(symReport.graphFingerprint())
                    .as("FairLockSpec (symmetry=true) fingerprint must remain bit-for-bit identical (workers=%d)", workers)
                    .isEqualTo(FAIR_LOCK_SYMMETRY_BASELINE_FP);
        }
    }
}
