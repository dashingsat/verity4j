package io.verity4j.core.purity.fixtures.impure_java_io;

import io.verity4j.core.annotation.VerifiedWorkflow;
import java.io.File;

@VerifiedWorkflow
public class ImpureJavaIoSpec {
    public String readFileName() {
        return new File("/tmp/forbidden").getName();
    }
}
