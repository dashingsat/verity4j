package io.verity4j.core.purity.fixtures.b1_impure_final_list_interface;

import io.verity4j.core.annotation.VerifiedWorkflow;
import java.util.ArrayList;
import java.util.List;

@VerifiedWorkflow
public class FinalListInterfaceSpec {
    private final List<String> log = new ArrayList<>();

    public List<String> log() {
        return log;
    }
}
