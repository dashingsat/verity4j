package io.verifiedworkflow.core.purity.fixtures.impure_nano_time;

import io.verifiedworkflow.core.annotation.VerifiedWorkflow;

@VerifiedWorkflow
public class ImpureNanoTimeSpec {
    public long nowNanos() {
        return System.nanoTime();
    }
}
