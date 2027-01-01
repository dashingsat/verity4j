package io.verity4j.core.purity.fixtures.p3_executor_service;

import io.verity4j.core.annotation.VerifiedWorkflow;
import java.util.concurrent.ExecutorService;

@VerifiedWorkflow
public class ExecutorServiceSpec {
    public void runOn(ExecutorService service) {
        service.execute(() -> {});
    }
}
