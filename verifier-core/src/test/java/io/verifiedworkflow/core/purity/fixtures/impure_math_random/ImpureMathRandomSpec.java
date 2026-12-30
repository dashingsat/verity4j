package io.verifiedworkflow.core.purity.fixtures.impure_math_random;

import io.verifiedworkflow.core.annotation.VerifiedWorkflow;

@VerifiedWorkflow
public class ImpureMathRandomSpec {
    public double jitter() {
        return Math.random();
    }
}
