package io.verity4j.core.purity.fixtures.p3_system_get_property;

import io.verity4j.core.annotation.VerifiedWorkflow;

@VerifiedWorkflow
public class SystemGetPropertySpec {
    public String home() {
        return System.getProperty("user.home");
    }
}
