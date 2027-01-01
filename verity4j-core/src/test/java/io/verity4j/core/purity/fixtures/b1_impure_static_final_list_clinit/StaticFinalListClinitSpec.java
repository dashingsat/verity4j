package io.verity4j.core.purity.fixtures.b1_impure_static_final_list_clinit;

import io.verity4j.core.annotation.VerifiedWorkflow;
import java.util.ArrayList;
import java.util.List;

@VerifiedWorkflow
public class StaticFinalListClinitSpec {
    private static final List<String> LEAK = new ArrayList<>();

    public List<String> leak() {
        return LEAK;
    }
}
