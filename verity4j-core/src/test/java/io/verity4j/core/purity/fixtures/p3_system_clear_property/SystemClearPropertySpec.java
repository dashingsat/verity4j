package io.verity4j.core.purity.fixtures.p3_system_clear_property;

import io.verity4j.core.annotation.VerifiedWorkflow;

@VerifiedWorkflow
public class SystemClearPropertySpec {
    public String clearProp() {
        return System.clearProperty("verity4j.test");
    }
}
