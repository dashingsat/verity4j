package io.verity4j.core.purity.fixtures.p3_system_out_lambda;

import io.verity4j.core.annotation.VerifiedWorkflow;

@VerifiedWorkflow
public class SystemOutLambdaSpec {
    public Runnable makeLogger(String msg) {
        return () -> System.out.println(msg);
    }
}
