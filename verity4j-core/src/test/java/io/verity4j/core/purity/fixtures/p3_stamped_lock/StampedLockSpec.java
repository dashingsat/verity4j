package io.verity4j.core.purity.fixtures.p3_stamped_lock;

import io.verity4j.core.annotation.VerifiedWorkflow;
import java.util.concurrent.locks.StampedLock;

@VerifiedWorkflow
public class StampedLockSpec {
    public long tryOptimistic() {
        return new StampedLock().tryOptimisticRead();
    }
}
