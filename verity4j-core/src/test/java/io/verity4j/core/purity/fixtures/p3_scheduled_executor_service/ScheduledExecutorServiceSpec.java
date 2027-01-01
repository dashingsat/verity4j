package io.verity4j.core.purity.fixtures.p3_scheduled_executor_service;

import io.verity4j.core.annotation.VerifiedWorkflow;
import java.util.concurrent.ScheduledExecutorService;

@VerifiedWorkflow
public class ScheduledExecutorServiceSpec {
    public boolean isShutdown(ScheduledExecutorService scheduler) {
        return scheduler.isShutdown();
    }
}
