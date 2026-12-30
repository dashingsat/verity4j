package io.verifiedworkflow.core.purity.fixtures.impure_uuid_random;

import io.verifiedworkflow.core.annotation.VerifiedWorkflow;
import java.util.UUID;

@VerifiedWorkflow
public class ImpureUuidRandomSpec {
    public String id() {
        return UUID.randomUUID().toString();
    }
}
