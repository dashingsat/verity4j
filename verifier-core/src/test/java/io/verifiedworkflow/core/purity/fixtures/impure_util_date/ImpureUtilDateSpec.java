package io.verifiedworkflow.core.purity.fixtures.impure_util_date;

import io.verifiedworkflow.core.annotation.VerifiedWorkflow;
import java.util.Date;

@VerifiedWorkflow
public class ImpureUtilDateSpec {
    public long legacyTimestamp() {
        return new Date().getTime();
    }
}
