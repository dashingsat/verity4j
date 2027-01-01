package io.verity4j.core.purity.fixtures.p3_thread_new;

import io.verity4j.core.annotation.VerifiedWorkflow;

@VerifiedWorkflow
public class ThreadNewSpec {
    public Object spawn() {
        return new Thread(() -> {});
    }
}
