package io.verity4j.core.purity.fixtures.p3_system_err_field_read;

import io.verity4j.core.annotation.VerifiedWorkflow;

@VerifiedWorkflow
public class SystemErrFieldReadSpec {
    public boolean hasStderr() {
        Object err = System.err;
        return err != null;
    }
}
