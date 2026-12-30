package io.verifiedworkflow.core.purity.fixtures.impure_thread_sleep;

import io.verifiedworkflow.core.annotation.VerifiedWorkflow;

@VerifiedWorkflow
public class ImpureThreadSleepSpec {
    public void snooze() throws InterruptedException {
        Thread.sleep(1L);
    }
}
