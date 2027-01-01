package io.verity4j.core.purity.fixtures.p3_system_identity_hash_code;

import io.verity4j.core.annotation.VerifiedWorkflow;

@VerifiedWorkflow
public class SystemIdentityHashCodeSpec {
    public int hashOf(Object obj) {
        return System.identityHashCode(obj);
    }
}
