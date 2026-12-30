package io.verifiedworkflow.core.purity.fixtures.impure_mutable_static_field;

import io.verifiedworkflow.core.annotation.VerifiedWorkflow;

@VerifiedWorkflow
public class ImpureMutableStaticFieldSpec {
    private static int shared;

    public int nextShared() {
        shared++;
        return shared;
    }
}
