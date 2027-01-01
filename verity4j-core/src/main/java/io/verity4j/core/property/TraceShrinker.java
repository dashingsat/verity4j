package io.verity4j.core.property;

import io.verity4j.core.engine.Violation;
import java.util.List;
import java.util.Objects;

/**
 * Three-pass delta-debugging counterexample shrinker for {@link PropertyExplorer}:
 * <ol>
 *   <li>Step-slice deletion ({@code ddmin})</li>
 *   <li>Per-choice binary search reduction toward {@code 0}</li>
 *   <li>Final cleanup {@code ddmin} pass</li>
 * </ol>
 */
final class TraceShrinker {

    @FunctionalInterface
    interface ReplayEvaluator<S> {
        TrialResult<S> replay(long[] candidateChoices);
    }

    record ChoiceSlice(int start, int end) {}

    record TrialResult<S>(
            int executedSteps,
            int initChoiceEnd,
            List<ChoiceSlice> stepSlices,
            long[] consumedChoices,
            Violation violation) {}

    private TraceShrinker() {}

    static <S> TrialResult<S> shrink(
            TrialResult<S> original,
            int maxShrinkIterations,
            ReplayEvaluator<S> evaluator) {
        Violation.Kind targetKind = original.violation().kind();
        String targetProp = original.violation().propertyName();
        TrialResult<S> best = original;
        int[] budget = new int[] {maxShrinkIterations};

        // Pass 1: Step-slice deletion delta debugging (ddmin)
        best = shrinkSlicesDdmin(best, targetKind, targetProp, budget, evaluator);

        // Pass 2: Choice-value binary-search reduction toward 0
        for (int idx = 0; idx < best.consumedChoices().length && budget[0] > 0; idx++) {
            long currentVal = best.consumedChoices()[idx];
            if (currentVal == 0L) {
                continue;
            }
            long[] zeroCand = best.consumedChoices().clone();
            zeroCand[idx] = 0L;
            TrialResult<S> zeroRes = tryShrinkCandidate(zeroCand, targetKind, targetProp, best, budget, evaluator);
            if (zeroRes != null) {
                best = zeroRes;
                continue;
            }

            long low = 0L;
            long high = currentVal;
            while (low + 1L < high && budget[0] > 0 && idx < best.consumedChoices().length) {
                long mid = low + ((high - low) >>> 1);
                long[] cand = best.consumedChoices().clone();
                cand[idx] = mid;
                TrialResult<S> midRes = tryShrinkCandidate(cand, targetKind, targetProp, best, budget, evaluator);
                if (midRes != null) {
                    best = midRes;
                    high = mid;
                } else {
                    low = mid;
                }
            }
        }

        // Pass 3: Final single-slice cleanup in case Pass 2 enabled further step deletion
        if (budget[0] > 0 && best.stepSlices().size() > 1) {
            best = shrinkSlicesDdmin(best, targetKind, targetProp, budget, evaluator);
        }

        return best;
    }

    static <S> int failingStepCount(TrialResult<S> result) {
        if (result.violation() != null && result.violation().prefix() != null) {
            return result.violation().prefix().steps().size();
        }
        return result.executedSteps();
    }

    private static <S> TrialResult<S> shrinkSlicesDdmin(
            TrialResult<S> initialBest,
            Violation.Kind targetKind,
            String targetProp,
            int[] budget,
            ReplayEvaluator<S> evaluator) {
        TrialResult<S> best = initialBest;
        if (best.stepSlices().isEmpty() || budget[0] <= 0) {
            return best;
        }

        int chunkSize = Math.max(1, best.stepSlices().size() / 2);
        while (budget[0] > 0 && !best.stepSlices().isEmpty()) {
            boolean improved = false;
            int n = best.stepSlices().size();
            for (int start = 0; start < n && budget[0] > 0; start += chunkSize) {
                int end = Math.min(start + chunkSize, n);
                long[] candidate = buildChoicesExcludingSlices(best, start, end);
                TrialResult<S> res = tryShrinkCandidate(candidate, targetKind, targetProp, best, budget, evaluator);
                if (res != null && isStrictlySmaller(res, best)) {
                    best = res;
                    improved = true;
                    int newN = best.stepSlices().size();
                    chunkSize = Math.min(chunkSize, Math.max(1, newN / 2));
                    break;
                }
            }
            if (!improved) {
                if (chunkSize == 1) {
                    break;
                }
                chunkSize = Math.max(1, chunkSize / 2);
            }
        }
        return best;
    }

    private static <S> TrialResult<S> tryShrinkCandidate(
            long[] candidateChoices,
            Violation.Kind targetKind,
            String targetProp,
            TrialResult<S> currentBest,
            int[] budget,
            ReplayEvaluator<S> evaluator) {
        if (budget[0] <= 0) {
            return null;
        }
        budget[0]--;
        TrialResult<S> res = evaluator.replay(candidateChoices);
        if (res.violation() == null) {
            return null;
        }
        if (res.violation().kind() != targetKind
                || !Objects.equals(res.violation().propertyName(), targetProp)) {
            return null;
        }
        if (failingStepCount(res) > failingStepCount(currentBest)) {
            return null;
        }
        return res;
    }

    private static <S> boolean isStrictlySmaller(TrialResult<S> candidate, TrialResult<S> best) {
        int candSteps = failingStepCount(candidate);
        int bestSteps = failingStepCount(best);
        if (candSteps < bestSteps) {
            return true;
        }
        if (candSteps == bestSteps) {
            if (candidate.stepSlices().size() < best.stepSlices().size()) {
                return true;
            }
            return candidate.consumedChoices().length < best.consumedChoices().length;
        }
        return false;
    }

    private static <S> long[] buildChoicesExcludingSlices(
            TrialResult<S> best,
            int excludeStart,
            int excludeEnd) {
        int totalLen = best.initChoiceEnd();
        for (int i = 0; i < best.stepSlices().size(); i++) {
            if (i >= excludeStart && i < excludeEnd) {
                continue;
            }
            ChoiceSlice slice = best.stepSlices().get(i);
            totalLen += (slice.end() - slice.start());
        }
        long[] result = new long[totalLen];
        int pos = 0;
        if (best.initChoiceEnd() > 0) {
            System.arraycopy(best.consumedChoices(), 0, result, 0, best.initChoiceEnd());
            pos = best.initChoiceEnd();
        }
        for (int i = 0; i < best.stepSlices().size(); i++) {
            if (i >= excludeStart && i < excludeEnd) {
                continue;
            }
            ChoiceSlice slice = best.stepSlices().get(i);
            int len = slice.end() - slice.start();
            if (len > 0) {
                System.arraycopy(best.consumedChoices(), slice.start(), result, pos, len);
                pos += len;
            }
        }
        return result;
    }
}
