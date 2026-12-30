package io.verifiedworkflow.core.purity.fixtures.impure_local_date_time_now;

import io.verifiedworkflow.core.annotation.VerifiedWorkflow;
import java.time.LocalDateTime;

@VerifiedWorkflow
public class ImpureLocalDateTimeNowSpec {
    public LocalDateTime now() {
        return LocalDateTime.now();
    }
}
