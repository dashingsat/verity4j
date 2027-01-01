package io.verity4j.core.purity.fixtures.impure_static_init;

import io.verity4j.core.annotation.VerifiedWorkflow;
import java.time.Instant;

@VerifiedWorkflow
public class ImpureStaticInitSpec {
    private static final Instant BOOT_TIME;

    static {
        BOOT_TIME = Instant.now();
    }

    public Instant bootTime() {
        return BOOT_TIME;
    }
}
