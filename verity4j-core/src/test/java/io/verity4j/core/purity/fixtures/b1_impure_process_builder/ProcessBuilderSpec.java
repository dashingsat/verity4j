package io.verity4j.core.purity.fixtures.b1_impure_process_builder;

import io.verity4j.core.annotation.VerifiedWorkflow;

@VerifiedWorkflow
public class ProcessBuilderSpec {
    public ProcessBuilder buildCommand() {
        return new ProcessBuilder("echo", "impure");
    }
}
