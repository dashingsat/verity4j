package io.verity4j.core.purity.fixtures.impure_instant_now;

import io.verity4j.core.annotation.VerifiedWorkflow;
import java.time.Instant;

@VerifiedWorkflow
public class ImpureInstantNowSpec {
    public Instant now() {
        return Instant.now();
    }
}
