package io.verity4j.core.purity.fixtures.p3_fork_join_pool;

import io.verity4j.core.annotation.VerifiedWorkflow;
import java.util.concurrent.ForkJoinPool;

@VerifiedWorkflow
public class ForkJoinPoolSpec {
    public int parallelism() {
        return ForkJoinPool.commonPool().getParallelism();
    }
}
