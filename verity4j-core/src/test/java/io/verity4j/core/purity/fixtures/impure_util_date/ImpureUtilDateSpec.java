package io.verity4j.core.purity.fixtures.impure_util_date;

import io.verity4j.core.annotation.VerifiedWorkflow;
import java.util.Date;

@VerifiedWorkflow
public class ImpureUtilDateSpec {
    public long legacyTimestamp() {
        return new Date().getTime();
    }
}
