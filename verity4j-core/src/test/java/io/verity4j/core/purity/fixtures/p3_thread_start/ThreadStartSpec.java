package io.verity4j.core.purity.fixtures.p3_thread_start;

import io.verity4j.core.annotation.VerifiedWorkflow;

@VerifiedWorkflow
public class ThreadStartSpec {
    public void launch(Thread t) {
        t.start();
    }
}
