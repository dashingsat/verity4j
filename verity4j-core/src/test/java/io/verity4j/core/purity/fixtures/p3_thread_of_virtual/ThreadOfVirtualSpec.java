package io.verity4j.core.purity.fixtures.p3_thread_of_virtual;

import io.verity4j.core.annotation.VerifiedWorkflow;

@VerifiedWorkflow
public class ThreadOfVirtualSpec {
    public Object virtualBuilder() {
        return Thread.ofVirtual();
    }
}
