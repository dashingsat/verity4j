package io.verity4j.core.purity.fixtures.b1_impure_final_atomic_int;

import io.verity4j.core.annotation.VerifiedWorkflow;
import java.util.concurrent.atomic.AtomicInteger;

@VerifiedWorkflow
public class FinalAtomicIntSpec {
    private final AtomicInteger counter = new AtomicInteger(0);

    public int next() {
        return counter.incrementAndGet();
    }
}
