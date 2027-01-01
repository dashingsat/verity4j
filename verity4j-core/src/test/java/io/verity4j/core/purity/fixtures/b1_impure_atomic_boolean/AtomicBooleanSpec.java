package io.verity4j.core.purity.fixtures.b1_impure_atomic_boolean;

import io.verity4j.core.annotation.VerifiedWorkflow;
import java.util.concurrent.atomic.AtomicBoolean;

@VerifiedWorkflow
public class AtomicBooleanSpec {
    public boolean toggle() {
        AtomicBoolean flag = new AtomicBoolean(false);
        return flag.compareAndSet(false, true);
    }
}
