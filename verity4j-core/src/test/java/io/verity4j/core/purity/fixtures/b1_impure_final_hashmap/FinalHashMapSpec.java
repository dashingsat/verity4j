package io.verity4j.core.purity.fixtures.b1_impure_final_hashmap;

import io.verity4j.core.annotation.VerifiedWorkflow;
import java.util.HashMap;

@VerifiedWorkflow
public class FinalHashMapSpec {
    private final HashMap<String, String> map = new HashMap<>();

    public HashMap<String, String> map() {
        return map;
    }
}
