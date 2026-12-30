package io.verifiedworkflow.core.purity.fixtures.impure_java_io;

import io.verifiedworkflow.core.annotation.VerifiedWorkflow;
import java.io.File;

@VerifiedWorkflow
public class ImpureJavaIoSpec {
    public String readFileName() {
        return new File("/tmp/forbidden").getName();
    }
}
