package io.verity4j.core.purity.fixtures.impure_mutable_instance_field;

import io.verity4j.core.annotation.VerifiedWorkflow;

@VerifiedWorkflow
public class ImpureMutableInstanceFieldSpec {
    private int count;

    public int nextCount() {
        count++;
        return count;
    }
}
