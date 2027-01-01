package io.verity4j.core.purity.fixtures.b1_clean_stateless_delegate;

public final class CleanHelper {
    private static final int MAX = 2;

    public int nextStep(int current) {
        return current < MAX ? current + 1 : current;
    }
}
