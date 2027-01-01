package io.verity4j.core.purity.fixtures.p3_random_generator_factory;

import io.verity4j.core.annotation.VerifiedWorkflow;
import java.util.random.RandomGeneratorFactory;

@VerifiedWorkflow
public class RandomGeneratorFactorySpec {
    public int next() {
        return RandomGeneratorFactory.getDefault().create().nextInt();
    }
}
