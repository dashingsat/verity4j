package io.verity4j.core.purity.fixtures.b1_impure_final_concurrent_map;

import io.verity4j.core.annotation.VerifiedWorkflow;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;

@VerifiedWorkflow
public class FinalConcurrentMapSpec {
    private final ConcurrentMap<String, String> store = new ConcurrentHashMap<>();

    public ConcurrentMap<String, String> store() {
        return store;
    }
}
