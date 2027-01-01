package io.verity4j.core.purity.fixtures.p3_system_out;

import io.verity4j.core.annotation.VerifiedWorkflow;

@VerifiedWorkflow
public class SystemOutSpec {
    public void log(String msg) {
        System.out.println(msg);
    }
}
