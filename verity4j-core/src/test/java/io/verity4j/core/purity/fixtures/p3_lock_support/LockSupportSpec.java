package io.verity4j.core.purity.fixtures.p3_lock_support;

import io.verity4j.core.annotation.VerifiedWorkflow;
import java.util.concurrent.locks.LockSupport;

@VerifiedWorkflow
public class LockSupportSpec {
    public void parkBriefly() {
        LockSupport.parkNanos(1L);
    }
}
