package io.verity4j.core.purity.fixtures.p3_reentrant_read_write_lock;

import io.verity4j.core.annotation.VerifiedWorkflow;
import java.util.concurrent.locks.ReentrantReadWriteLock;

@VerifiedWorkflow
public class ReentrantReadWriteLockSpec {
    public int readHoldCount() {
        return new ReentrantReadWriteLock().getReadHoldCount();
    }
}
