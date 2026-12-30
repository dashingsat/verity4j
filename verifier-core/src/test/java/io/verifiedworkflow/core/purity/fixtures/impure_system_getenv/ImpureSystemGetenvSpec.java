package io.verifiedworkflow.core.purity.fixtures.impure_system_getenv;

import io.verifiedworkflow.core.annotation.VerifiedWorkflow;

@VerifiedWorkflow
public class ImpureSystemGetenvSpec {
    public String readEnv() {
        return System.getenv("PATH");
    }
}
