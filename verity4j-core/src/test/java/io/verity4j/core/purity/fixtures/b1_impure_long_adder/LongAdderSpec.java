package io.verity4j.core.purity.fixtures.b1_impure_long_adder;

import io.verity4j.core.annotation.VerifiedWorkflow;
import java.util.concurrent.atomic.LongAdder;

@VerifiedWorkflow
public class LongAdderSpec {
    public long sumOne() {
        LongAdder adder = new LongAdder();
        adder.increment();
        return adder.sum();
    }
}
