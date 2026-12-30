package io.verifiedworkflow.core.purity.fixtures.impure_util_random;

import io.verifiedworkflow.core.annotation.VerifiedWorkflow;
import java.util.Random;

@VerifiedWorkflow
public class ImpureUtilRandomSpec {
    public int roll() {
        return new Random().nextInt();
    }
}
