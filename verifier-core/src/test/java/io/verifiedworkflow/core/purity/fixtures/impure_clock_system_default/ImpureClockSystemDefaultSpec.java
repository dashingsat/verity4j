package io.verifiedworkflow.core.purity.fixtures.impure_clock_system_default;

import io.verifiedworkflow.core.annotation.VerifiedWorkflow;
import java.time.Clock;

@VerifiedWorkflow
public class ImpureClockSystemDefaultSpec {
    public Clock defaultClock() {
        return Clock.systemDefaultZone();
    }
}
