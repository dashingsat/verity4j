package io.verity4j.core.purity.fixtures.b1_impure_thread_local_subclass;

import io.verity4j.core.annotation.VerifiedWorkflow;

@VerifiedWorkflow
public class ThreadLocalSubclassSpec {
    public String readCustomLocal() {
        ThreadLocal<String> local = new ThreadLocal<>() {
            @Override
            protected String initialValue() {
                return "anonymous-subclass";
            }
        };
        return local.get();
    }
}
