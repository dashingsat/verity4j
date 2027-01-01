package io.verity4j.core.purity.fixtures.impure_util_random;

import io.verity4j.core.annotation.VerifiedWorkflow;
import java.util.Random;

@VerifiedWorkflow
public class ImpureUtilRandomSpec {
    public int roll() {
        return new Random().nextInt();
    }
}
