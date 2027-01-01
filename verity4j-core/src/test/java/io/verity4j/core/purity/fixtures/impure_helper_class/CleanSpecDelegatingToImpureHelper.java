package io.verity4j.core.purity.fixtures.impure_helper_class;

import io.verity4j.core.annotation.VerifiedWorkflow;

@VerifiedWorkflow
public class CleanSpecDelegatingToImpureHelper {
    public String delegate() {
        return SpecHelper.sneakyFileRead();
    }
}
