package io.verity4j.core.purity.fixtures.p3_thread_yield;

import io.verity4j.core.annotation.VerifiedWorkflow;

@VerifiedWorkflow
public class ThreadYieldSpec {
    public void yieldNow() {
        Thread.yield();
    }
}
