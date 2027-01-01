package io.verity4j.core.purity.fixtures.impure_mutable_static_field;

import io.verity4j.core.annotation.VerifiedWorkflow;

@VerifiedWorkflow
public class ImpureMutableStaticFieldSpec {
    private static int shared;

    public int nextShared() {
        shared++;
        return shared;
    }
}
