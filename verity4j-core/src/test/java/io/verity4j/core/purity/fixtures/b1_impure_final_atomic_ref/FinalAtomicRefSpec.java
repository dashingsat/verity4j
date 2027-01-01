package io.verity4j.core.purity.fixtures.b1_impure_final_atomic_ref;

import io.verity4j.core.annotation.VerifiedWorkflow;
import java.util.concurrent.atomic.AtomicReference;

@VerifiedWorkflow
public class FinalAtomicRefSpec {
    private final AtomicReference<String> ref = new AtomicReference<>("init");

    public String current() {
        return ref.get();
    }
}
