package io.verifiedworkflow.core.purity.fixtures.impure_instant_now;

import io.verifiedworkflow.core.annotation.VerifiedWorkflow;
import java.time.Instant;

@VerifiedWorkflow
public class ImpureInstantNowSpec {
    public Instant now() {
        return Instant.now();
    }
}
