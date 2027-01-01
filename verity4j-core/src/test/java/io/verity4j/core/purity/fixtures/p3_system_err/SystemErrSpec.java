package io.verity4j.core.purity.fixtures.p3_system_err;

import io.verity4j.core.annotation.VerifiedWorkflow;

@VerifiedWorkflow
public class SystemErrSpec {
    public void warn(String msg) {
        System.err.println(msg);
    }
}
