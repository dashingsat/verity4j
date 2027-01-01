package io.verity4j.core.purity.fixtures.impure_lambda_method_ref;

import io.verity4j.core.annotation.VerifiedWorkflow;
import java.time.Instant;
import java.util.function.Supplier;

@VerifiedWorkflow
public class ImpureLambdaMethodRefSpec {
    public Instant captureClock() {
        Supplier<Instant> clock = Instant::now;
        return clock.get();
    }
}
