package io.verity4j.core.purity.fixtures.b1_impure_runtime;

import io.verity4j.core.annotation.VerifiedWorkflow;

@VerifiedWorkflow
public class RuntimeSpec {
    public int cpus() {
        return Runtime.getRuntime().availableProcessors();
    }
}
