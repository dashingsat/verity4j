package io.verity4j.core.purity.fixtures.p3_thread_of_platform;

import io.verity4j.core.annotation.VerifiedWorkflow;

@VerifiedWorkflow
public class ThreadOfPlatformSpec {
    public Object platformBuilder() {
        return Thread.ofPlatform();
    }
}
