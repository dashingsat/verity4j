package io.verity4j.core.purity.fixtures.p3_reentrant_lock;

import io.verity4j.core.annotation.VerifiedWorkflow;
import java.util.concurrent.locks.ReentrantLock;

@VerifiedWorkflow
public class ReentrantLockSpec {
    public void lockAndUnlock() {
        ReentrantLock lock = new ReentrantLock();
        lock.lock();
        lock.unlock();
    }
}
