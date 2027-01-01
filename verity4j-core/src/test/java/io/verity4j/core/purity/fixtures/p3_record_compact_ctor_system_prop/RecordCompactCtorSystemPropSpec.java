package io.verity4j.core.purity.fixtures.p3_record_compact_ctor_system_prop;

import io.verity4j.core.annotation.VerifiedWorkflow;

@VerifiedWorkflow
public class RecordCompactCtorSystemPropSpec {
    public record ImpureState(String label) {
        public ImpureState {
            if (label == null) {
                label = System.getProperty("default.label", "unknown");
            }
        }
    }
}
