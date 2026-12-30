package io.verifiedworkflow.core.purity.fixtures.impure_completable_future;

import io.verifiedworkflow.core.annotation.VerifiedWorkflow;
import java.util.concurrent.CompletableFuture;

@VerifiedWorkflow
public class ImpureCompletableFutureSpec {
    public CompletableFuture<Integer> asyncLeak() {
        return CompletableFuture.supplyAsync(() -> 1);
    }
}
