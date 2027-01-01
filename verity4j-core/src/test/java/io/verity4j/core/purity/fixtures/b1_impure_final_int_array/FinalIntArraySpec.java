package io.verity4j.core.purity.fixtures.b1_impure_final_int_array;

import io.verity4j.core.annotation.VerifiedWorkflow;

@VerifiedWorkflow
public class FinalIntArraySpec {
    private final int[] counts = new int[4];

    public int first() {
        return counts[0];
    }
}
