package io.verity4j.core.purity.fixtures.p3_thread_pool_executor;

import io.verity4j.core.annotation.VerifiedWorkflow;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

@VerifiedWorkflow
public class ThreadPoolExecutorSpec {
    public int poolSize() {
        ThreadPoolExecutor pool = new ThreadPoolExecutor(1, 1, 0L, TimeUnit.MILLISECONDS, new LinkedBlockingQueue<>());
        return pool.getCorePoolSize();
    }
}
