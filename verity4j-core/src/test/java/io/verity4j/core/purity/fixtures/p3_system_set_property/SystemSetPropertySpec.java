package io.verity4j.core.purity.fixtures.p3_system_set_property;

import io.verity4j.core.annotation.VerifiedWorkflow;

@VerifiedWorkflow
public class SystemSetPropertySpec {
    public String setProp() {
        return System.setProperty("verity4j.test", "1");
    }
}
