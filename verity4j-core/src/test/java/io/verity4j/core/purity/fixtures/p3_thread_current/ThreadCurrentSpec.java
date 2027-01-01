package io.verity4j.core.purity.fixtures.p3_thread_current;

import io.verity4j.core.annotation.VerifiedWorkflow;

@VerifiedWorkflow
public class ThreadCurrentSpec {
    public String currentName() {
        return Thread.currentThread().getName();
    }
}
