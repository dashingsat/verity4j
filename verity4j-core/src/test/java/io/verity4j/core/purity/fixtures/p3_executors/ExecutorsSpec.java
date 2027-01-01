package io.verity4j.core.purity.fixtures.p3_executors;

import io.verity4j.core.annotation.VerifiedWorkflow;
import java.util.concurrent.Executors;

@VerifiedWorkflow
public class ExecutorsSpec {
    public Object createPool() {
        return Executors.newSingleThreadExecutor();
    }
}
