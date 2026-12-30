package io.verifiedworkflow.core.purity.fixtures.impure_mutable_instance_field;

import io.verifiedworkflow.core.annotation.VerifiedWorkflow;

@VerifiedWorkflow
public class ImpureMutableInstanceFieldSpec {
    private int count;

    public int nextCount() {
        count++;
        return count;
    }
}
