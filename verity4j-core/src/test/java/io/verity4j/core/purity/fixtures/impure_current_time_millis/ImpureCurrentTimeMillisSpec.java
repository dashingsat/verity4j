package io.verity4j.core.purity.fixtures.impure_current_time_millis;

import io.verity4j.core.annotation.VerifiedWorkflow;

@VerifiedWorkflow
public class ImpureCurrentTimeMillisSpec {
    public long nowMillis() {
        return System.currentTimeMillis();
    }
}
