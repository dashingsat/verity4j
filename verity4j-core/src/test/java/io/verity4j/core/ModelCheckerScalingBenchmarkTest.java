package io.verity4j.core;

import static org.assertj.core.api.Assertions.assertThat;

import io.verity4j.core.annotation.Action;
import io.verity4j.core.annotation.InitialState;
import io.verity4j.core.annotation.Invariant;
import io.verity4j.core.annotation.StepInvariant;
import io.verity4j.core.annotation.VerifiedWorkflow;
import io.verity4j.core.effect.Effect;
import io.verity4j.core.effect.StepResult;
import io.verity4j.core.engine.JavaModelChecker;
import io.verity4j.core.engine.VerificationOptions;
import io.verity4j.core.engine.VerificationReport;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * Reproducible scaling benchmark suite (REQ-P4-002) measuring single-threaded ({@code workers(1)})
 * and multi-threaded ({@code workers(4)}) throughput across exact 1,000-, 10,000-, and 50,000-state
 * synthetic workflow models.
 *
 * <p>Tagged {@code @Tag("benchmark")} so it is excluded from default {@code ./gradlew test} /
 * {@code ./gradlew check} and executed on demand via {@code ./gradlew benchmark}.
 */
@Tag("benchmark")
class ModelCheckerScalingBenchmarkTest {

    public sealed interface BenchEffect extends Effect permits BenchEffect.RowStep, BenchEffect.ColStep {
        record RowStep(int nextRow) implements BenchEffect {}

        record ColStep(int nextCol) implements BenchEffect {}
    }

    public record BenchState(int row, int col, int phase) {}

    /**
     * Exact {@code rows * cols * 2}-state synthetic grid workflow exercising actions, invariants,
     * step invariants, and typed effect emissions across wide BFS frontiers.
     */
    @VerifiedWorkflow(name = "SyntheticScalingGridSpec")
    static final class SyntheticScalingGridSpec {
        private final int maxRows;
        private final int maxCols;

        SyntheticScalingGridSpec(int maxRows, int maxCols) {
            this.maxRows = maxRows;
            this.maxCols = maxCols;
        }

        @InitialState
        public BenchState initial() {
            return new BenchState(0, 0, 0);
        }

        @Action(name = "advanceRow")
        public StepResult<BenchState, BenchEffect> advanceRow(BenchState s) {
            if (s.row() + 1 >= maxRows) {
                return StepResult.disabled();
            }
            int nextRow = s.row() + 1;
            return StepResult.of(
                    new BenchState(nextRow, s.col(), s.phase()),
                    List.of(new BenchEffect.RowStep(nextRow)),
                    "row+1");
        }

        @Action(name = "advanceCol")
        public StepResult<BenchState, BenchEffect> advanceCol(BenchState s) {
            if (s.col() + 1 >= maxCols) {
                return StepResult.disabled();
            }
            int nextCol = s.col() + 1;
            return StepResult.of(
                    new BenchState(s.row(), nextCol, s.phase()),
                    List.of(new BenchEffect.ColStep(nextCol)),
                    "col+1");
        }

        @Action(name = "togglePhase")
        public StepResult<BenchState, BenchEffect> togglePhase(BenchState s) {
            return StepResult.of(new BenchState(s.row(), s.col(), 1 - s.phase()), "toggle");
        }

        @Action(name = "retreatRowInPhase1")
        public StepResult<BenchState, BenchEffect> retreatRowInPhase1(BenchState s) {
            if (s.phase() != 1 || s.row() <= 0) {
                return StepResult.disabled();
            }
            return StepResult.of(new BenchState(s.row() - 1, s.col(), s.phase()), "row-1");
        }

        @Invariant("withinBounds")
        public boolean withinBounds(BenchState s) {
            return s.row() >= 0
                    && s.row() < maxRows
                    && s.col() >= 0
                    && s.col() < maxCols
                    && (s.phase() == 0 || s.phase() == 1);
        }

        @StepInvariant("monotonicColumn")
        public boolean monotonicColumn(BenchState prev, BenchState next) {
            return next.col() >= prev.col();
        }
    }

    private record BenchMeasurement(
            int targetStates,
            int workers,
            int distinctStates,
            int totalTransitions,
            double elapsedMs,
            double statesPerSec,
            double transitionsPerSec,
            double peakHeapDeltaMB,
            String fingerprint) {}

    @Test
    void measureThroughputAcross1k10kAnd50kStateSyntheticModels() {
        // Brief JIT warmup on a small 200-state instance
        SyntheticScalingGridSpec warmupSpec = new SyntheticScalingGridSpec(10, 10);
        VerificationOptions warmupOpts = VerificationOptions.defaults()
                .withMaxStates(500)
                .withCheckIdempotence(false)
                .withCheckLiveness(false);
        JavaModelChecker.verify(warmupSpec, warmupOpts.withWorkers(1));
        JavaModelChecker.verify(warmupSpec, warmupOpts.withWorkers(4));

        int[][] tiers = new int[][] {
            {20, 25, 1_000},
            {50, 100, 10_000},
            {100, 250, 50_000}
        };

        List<String> rows = new ArrayList<>();
        for (int[] tier : tiers) {
            int maxRows = tier[0];
            int maxCols = tier[1];
            int expectedStates = tier[2];
            SyntheticScalingGridSpec spec = new SyntheticScalingGridSpec(maxRows, maxCols);

            BenchMeasurement w1 = measure(spec, expectedStates, 1);
            BenchMeasurement w4 = measure(spec, expectedStates, 4);

            assertThat(w1.distinctStates()).isEqualTo(expectedStates);
            assertThat(w4.distinctStates()).isEqualTo(expectedStates);
            assertThat(w4.totalTransitions()).isEqualTo(w1.totalTransitions());
            assertThat(w4.fingerprint())
                    .as("workers(1) and workers(4) must produce identical fingerprint for %d-state model", expectedStates)
                    .isEqualTo(w1.fingerprint());
            assertThat(w1.statesPerSec()).isGreaterThan(0.0);
            assertThat(w1.transitionsPerSec()).isGreaterThan(0.0);
            assertThat(w4.statesPerSec()).isGreaterThan(0.0);
            assertThat(w4.transitionsPerSec()).isGreaterThan(0.0);

            double speedup = w1.elapsedMs() / Math.max(w4.elapsedMs(), 0.001);
            rows.add(String.format(
                    "| %7d | %11d | %9.2f | %10.0f | %11.0f | %9.2f | %10.0f | %11.0f | %6.2fx | %7.2f / %7.2f |",
                    expectedStates,
                    w1.totalTransitions(),
                    w1.elapsedMs(),
                    w1.statesPerSec(),
                    w1.transitionsPerSec(),
                    w4.elapsedMs(),
                    w4.statesPerSec(),
                    w4.transitionsPerSec(),
                    speedup,
                    w1.peakHeapDeltaMB(),
                    w4.peakHeapDeltaMB()));
        }

        System.out.println();
        System.out.println("=== verity4j JavaModelChecker Scaling Benchmark (workers=1 vs workers=4) ===");
        System.out.println("|  States | Transitions | W1 ms     | W1 st/s    | W1 tr/s     | W4 ms     | W4 st/s    | W4 tr/s     | Speedup | HeapDelta MB (1/4) |");
        System.out.println("|--------:|------------:|----------:|-----------:|------------:|----------:|-----------:|------------:|--------:|-------------------:|");
        for (String row : rows) {
            System.out.println(row);
        }
        System.out.println();
    }

    private static BenchMeasurement measure(
            SyntheticScalingGridSpec spec,
            int expectedStates,
            int workers) {
        VerificationOptions options = VerificationOptions.defaults()
                .withMaxStates(expectedStates + 1_000)
                .withCheckIdempotence(false)
                .withCheckLiveness(false)
                .withWorkers(workers);

        Runtime rt = Runtime.getRuntime();
        long heapBefore = Math.max(0L, rt.totalMemory() - rt.freeMemory());
        long startNanos = System.nanoTime();
        VerificationReport<BenchState> report = JavaModelChecker.verify(spec, options);
        long elapsedNanos = Math.max(1L, System.nanoTime() - startNanos);
        long heapAfter = Math.max(0L, rt.totalMemory() - rt.freeMemory());

        assertThat(report.passed())
                .as("Benchmark model (%d states, workers=%d) must pass", expectedStates, workers)
                .isTrue();
        assertThat(report.violations()).isEmpty();

        double elapsedSec = elapsedNanos / 1_000_000_000.0;
        double elapsedMs = elapsedNanos / 1_000_000.0;
        double statesPerSec = report.distinctStates() / elapsedSec;
        double transitionsPerSec = report.totalTransitions() / elapsedSec;
        double peakHeapDeltaMB = Math.max(0L, heapAfter - heapBefore) / (1024.0 * 1024.0);

        return new BenchMeasurement(
                expectedStates,
                workers,
                report.distinctStates(),
                report.totalTransitions(),
                elapsedMs,
                statesPerSec,
                transitionsPerSec,
                peakHeapDeltaMB,
                report.graphFingerprint());
    }
}
