package io.verity4j.core.purity.fixtures.b1_impure_thread_local_direct;

import io.verity4j.core.annotation.VerifiedWorkflow;

@VerifiedWorkflow
public class ThreadLocalDirectSpec {
    public String readLocal() {
        ThreadLocal<String> local = ThreadLocal.withInitial(() -> "leaked");
        return local.get();
    }
}
