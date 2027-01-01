package io.verity4j.core.purity.fixtures.impure_thread_sleep;

import io.verity4j.core.annotation.VerifiedWorkflow;

@VerifiedWorkflow
public class ImpureThreadSleepSpec {
    public void snooze() throws InterruptedException {
        Thread.sleep(1L);
    }
}
