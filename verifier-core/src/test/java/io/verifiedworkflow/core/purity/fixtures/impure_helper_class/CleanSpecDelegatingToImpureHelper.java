package io.verifiedworkflow.core.purity.fixtures.impure_helper_class;

import io.verifiedworkflow.core.annotation.VerifiedWorkflow;

@VerifiedWorkflow
public class CleanSpecDelegatingToImpureHelper {
    public String delegate() {
        return SpecHelper.sneakyFileRead();
    }
}
