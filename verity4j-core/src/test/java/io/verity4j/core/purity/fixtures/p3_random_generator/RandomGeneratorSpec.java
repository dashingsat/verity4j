package io.verity4j.core.purity.fixtures.p3_random_generator;

import io.verity4j.core.annotation.VerifiedWorkflow;
import java.util.random.RandomGenerator;

@VerifiedWorkflow
public class RandomGeneratorSpec {
    public int next() {
        return RandomGenerator.getDefault().nextInt();
    }
}
