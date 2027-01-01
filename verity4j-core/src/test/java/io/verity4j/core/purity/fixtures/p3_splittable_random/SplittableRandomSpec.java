package io.verity4j.core.purity.fixtures.p3_splittable_random;

import io.verity4j.core.annotation.VerifiedWorkflow;
import java.util.SplittableRandom;

@VerifiedWorkflow
public class SplittableRandomSpec {
    public int next() {
        return new SplittableRandom(1L).nextInt();
    }
}
