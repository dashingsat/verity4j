package io.verifiedworkflow.core.purity.fixtures.impure_nio_file;

import io.verifiedworkflow.core.annotation.VerifiedWorkflow;
import java.nio.file.Files;
import java.nio.file.Path;

@VerifiedWorkflow
public class ImpureNioFileSpec {
    public String readPath() throws Exception {
        return Files.readString(Path.of("/tmp/forbidden"));
    }
}
