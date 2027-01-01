package io.verity4j.core.purity.fixtures.b1_impure_final_map_interface;

import io.verity4j.core.annotation.VerifiedWorkflow;
import java.util.Map;

@VerifiedWorkflow
public class FinalMapInterfaceSpec {
    private final Map<String, String> cache = Map.of("k", "v");

    public Map<String, String> cache() {
        return cache;
    }
}
