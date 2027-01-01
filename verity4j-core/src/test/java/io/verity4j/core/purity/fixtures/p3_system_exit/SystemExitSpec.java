package io.verity4j.core.purity.fixtures.p3_system_exit;

import io.verity4j.core.annotation.VerifiedWorkflow;

@VerifiedWorkflow
public class SystemExitSpec {
    public void abort() {
        System.exit(1);
    }
}
