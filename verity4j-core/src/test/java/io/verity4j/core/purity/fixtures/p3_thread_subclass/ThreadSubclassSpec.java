package io.verity4j.core.purity.fixtures.p3_thread_subclass;

import io.verity4j.core.annotation.VerifiedWorkflow;

@VerifiedWorkflow
public class ThreadSubclassSpec {
    public static class CustomWorkerThread extends Thread {
        @Override
        public void run() {
            // no-op
        }
    }
}
