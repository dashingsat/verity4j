package io.verity4j.core.purity.fixtures.impure_math_random;

import io.verity4j.core.annotation.VerifiedWorkflow;

@VerifiedWorkflow
public class ImpureMathRandomSpec {
    public double jitter() {
        return Math.random();
    }
}
