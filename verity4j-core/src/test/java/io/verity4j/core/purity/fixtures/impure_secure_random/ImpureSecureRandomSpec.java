package io.verity4j.core.purity.fixtures.impure_secure_random;

import io.verity4j.core.annotation.VerifiedWorkflow;
import java.security.SecureRandom;

@VerifiedWorkflow
public class ImpureSecureRandomSpec {
    public int rollSecure() {
        return new SecureRandom().nextInt();
    }
}
