package io.verity4j.core.purity.fixtures.p3_record_compact_ctor_instant_now;

import io.verity4j.core.annotation.VerifiedWorkflow;
import java.time.Instant;
import java.util.function.Supplier;

@VerifiedWorkflow
public class RecordCompactCtorInstantNowSpec {
    public record ImpureTimedState(Instant createdAt) {
        public ImpureTimedState {
            if (createdAt == null) {
                Supplier<Instant> now = Instant::now;
                createdAt = now.get();
            }
        }
    }
}
