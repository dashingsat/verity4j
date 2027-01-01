package io.verity4j.core.purity.fixtures.impure_local_date_time_now;

import io.verity4j.core.annotation.VerifiedWorkflow;
import java.time.LocalDateTime;

@VerifiedWorkflow
public class ImpureLocalDateTimeNowSpec {
    public LocalDateTime now() {
        return LocalDateTime.now();
    }
}
