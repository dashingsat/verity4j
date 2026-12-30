package io.verifiedworkflow.core.purity.fixtures.impure_current_time_millis;

import io.verifiedworkflow.core.annotation.VerifiedWorkflow;

@VerifiedWorkflow
public class ImpureCurrentTimeMillisSpec {
    public long nowMillis() {
        return System.currentTimeMillis();
    }
}
