package io.verity4j.core.purity.fixtures.p3_thread_builder;

import io.verity4j.core.annotation.VerifiedWorkflow;

@VerifiedWorkflow
public class ThreadBuilderSpec {
    public Object configure(Thread.Builder builder) {
        return builder.name("worker");
    }
}
