package io.verity4j.core.purity.fixtures.impure_nano_time;

import io.verity4j.core.annotation.VerifiedWorkflow;

@VerifiedWorkflow
public class ImpureNanoTimeSpec {
    public long nowNanos() {
        return System.nanoTime();
    }
}
