package io.verity4j.core.purity.fixtures.p3_custom_executor;

import io.verity4j.core.annotation.VerifiedWorkflow;
import java.util.concurrent.Executor;

@VerifiedWorkflow
public class CustomExecutorSpec {

    public static final class DirectExecutor implements Executor {
        @Override
        public void execute(Runnable command) {
            command.run();
        }
    }

    public void dispatch(Runnable task) {
        new DirectExecutor().execute(task);
    }
}
