package io.verity4j.core.purity.fixtures.impure_system_getenv;

import io.verity4j.core.annotation.VerifiedWorkflow;

@VerifiedWorkflow
public class ImpureSystemGetenvSpec {
    public String readEnv() {
        return System.getenv("PATH");
    }
}
