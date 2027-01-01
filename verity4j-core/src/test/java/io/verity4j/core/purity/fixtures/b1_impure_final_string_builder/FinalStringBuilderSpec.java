package io.verity4j.core.purity.fixtures.b1_impure_final_string_builder;

import io.verity4j.core.annotation.VerifiedWorkflow;

@VerifiedWorkflow
public class FinalStringBuilderSpec {
    private final StringBuilder buffer = new StringBuilder();

    public String current() {
        return buffer.toString();
    }
}
