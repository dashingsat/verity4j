package io.verity4j.core.purity.fixtures.b1_impure_static_final_hashset;

import io.verity4j.core.annotation.VerifiedWorkflow;
import java.util.HashSet;

@VerifiedWorkflow
public class StaticFinalHashSetSpec {
    private static final HashSet<String> TAGS = new HashSet<>();

    public HashSet<String> tags() {
        return TAGS;
    }
}
