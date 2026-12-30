package io.verifiedworkflow.core.purity.fixtures.impure_thread_local_random;

import io.verifiedworkflow.core.annotation.VerifiedWorkflow;
import java.util.concurrent.ThreadLocalRandom;

@VerifiedWorkflow
public class ImpureThreadLocalRandomSpec {
    public int nextRandom() {
        return ThreadLocalRandom.current().nextInt();
    }
}
