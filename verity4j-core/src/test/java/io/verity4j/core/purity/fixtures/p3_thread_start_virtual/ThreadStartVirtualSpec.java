package io.verity4j.core.purity.fixtures.p3_thread_start_virtual;

import io.verity4j.core.annotation.VerifiedWorkflow;

@VerifiedWorkflow
public class ThreadStartVirtualSpec {
    public void launchVirtual() {
        Thread.startVirtualThread(() -> {});
    }
}
