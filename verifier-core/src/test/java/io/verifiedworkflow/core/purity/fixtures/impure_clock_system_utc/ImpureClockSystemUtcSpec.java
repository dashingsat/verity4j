package io.verifiedworkflow.core.purity.fixtures.impure_clock_system_utc;

import io.verifiedworkflow.core.annotation.VerifiedWorkflow;
import java.time.Clock;

@VerifiedWorkflow
public class ImpureClockSystemUtcSpec {
    public Clock utcClock() {
        return Clock.systemUTC();
    }
}
