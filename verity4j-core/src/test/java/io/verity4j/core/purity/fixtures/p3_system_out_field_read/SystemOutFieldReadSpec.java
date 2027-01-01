package io.verity4j.core.purity.fixtures.p3_system_out_field_read;

import io.verity4j.core.annotation.VerifiedWorkflow;

@VerifiedWorkflow
public class SystemOutFieldReadSpec {
    public boolean hasStdout() {
        Object out = System.out;
        return out != null;
    }
}
