package io.verifiedworkflow.core.purity.fixtures.impure_stream_lambda_uuid;

import io.verifiedworkflow.core.annotation.VerifiedWorkflow;
import java.util.List;
import java.util.UUID;

@VerifiedWorkflow
public class ImpureStreamLambdaUuidSpec {
    public List<UUID> generateIds() {
        return List.of(1).stream().map(i -> UUID.randomUUID()).toList();
    }
}
