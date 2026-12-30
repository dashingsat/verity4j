package io.verifiedworkflow.core.purity.fixtures.impure_secure_random;

import io.verifiedworkflow.core.annotation.VerifiedWorkflow;
import java.security.SecureRandom;

@VerifiedWorkflow
public class ImpureSecureRandomSpec {
    public int rollSecure() {
        return new SecureRandom().nextInt();
    }
}
