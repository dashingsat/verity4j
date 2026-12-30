package io.verifiedworkflow.core.purity.fixtures.impure_java_net;

import io.verifiedworkflow.core.annotation.VerifiedWorkflow;
import java.net.Socket;

@VerifiedWorkflow
public class ImpureJavaNetSpec {
    public boolean checkSocket() {
        return new Socket().isConnected();
    }
}
