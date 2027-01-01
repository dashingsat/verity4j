package io.verity4j.core.purity.fixtures.impure_uuid_random;

import io.verity4j.core.annotation.VerifiedWorkflow;
import java.util.UUID;

@VerifiedWorkflow
public class ImpureUuidRandomSpec {
    public String id() {
        return UUID.randomUUID().toString();
    }
}
