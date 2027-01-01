package io.verity4j.core.purity.fixtures.impure_thread_local_random;

import io.verity4j.core.annotation.VerifiedWorkflow;
import java.util.concurrent.ThreadLocalRandom;

@VerifiedWorkflow
public class ImpureThreadLocalRandomSpec {
    public int nextRandom() {
        return ThreadLocalRandom.current().nextInt();
    }
}
