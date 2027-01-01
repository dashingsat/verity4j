package io.verity4j.core.purity.fixtures.p3_system_in;

import io.verity4j.core.annotation.VerifiedWorkflow;

@VerifiedWorkflow
public class SystemInSpec {
    public boolean hasInputStream() {
        Object in = System.in;
        return in != null;
    }
}
