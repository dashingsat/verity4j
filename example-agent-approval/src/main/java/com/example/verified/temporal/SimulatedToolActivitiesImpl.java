package com.example.verified.temporal;

import com.example.verified.spec.ExternalState;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Thread-safe simulated external tool activity implementation supporting fault injection,
 * scripted conformance outcomes, transient probe/compensation transport failures, and
 * execution-time hooks.
 */
public class SimulatedToolActivitiesImpl implements ToolExecutionActivities {

    public enum FaultMode {
        NORMAL,
        TIMEOUT_AFTER_APPLY,
        TIMEOUT_BEFORE_APPLY,
        TIMEOUT_BEFORE_APPLY_THEN_SUCCEED,
        FAIL_CLEANLY
    }

    public static final class TargetRecord {
        private volatile ExternalState state = ExternalState.NotApplied;
        private volatile int appliedVersion = 0;
        private final AtomicInteger executeCallCount = new AtomicInteger(0);
        private final AtomicInteger probeCallCount = new AtomicInteger(0);
        private final AtomicInteger compensateCallCount = new AtomicInteger(0);

        public ExternalState getState() {
            return state;
        }

        public int getAppliedVersion() {
            return appliedVersion;
        }

        public int getExecuteCallCount() {
            return executeCallCount.get();
        }

        public int getProbeCallCount() {
            return probeCallCount.get();
        }

        public int getCompensateCallCount() {
            return compensateCallCount.get();
        }

        void setState(ExternalState state) {
            this.state = state;
        }

        void setAppliedVersion(int appliedVersion) {
            this.appliedVersion = appliedVersion;
        }

        int incrementExecuteCalls() {
            return executeCallCount.incrementAndGet();
        }

        int incrementProbeCalls() {
            return probeCallCount.incrementAndGet();
        }

        int incrementCompensateCalls() {
            return compensateCallCount.incrementAndGet();
        }
    }

    private final ConcurrentHashMap<String, TargetRecord> records = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<String, FaultMode> faultModes = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<String, Long> executionDelaysMs = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<String, ConcurrentLinkedQueue<ToolCallResult>> scriptedOutcomes =
            new ConcurrentHashMap<>();
    private final ConcurrentHashMap<String, Boolean> executeThrowsAfterApply = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<String, AtomicInteger> transientProbeFailures = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<String, AtomicInteger> transientCompensateFailures =
            new ConcurrentHashMap<>();
    private final ConcurrentHashMap<String, Runnable> onBeforeExecuteHook = new ConcurrentHashMap<>();

    public void configureFaultMode(String workflowId, FaultMode mode, long delayMs) {
        Objects.requireNonNull(workflowId, "workflowId must not be null");
        records.computeIfAbsent(workflowId, id -> new TargetRecord());
        faultModes.put(workflowId, mode == null ? FaultMode.NORMAL : mode);
        executionDelaysMs.put(workflowId, Math.max(0L, delayMs));
    }

    public void scriptOutcomes(String workflowId, List<ToolCallResult> outcomes) {
        Objects.requireNonNull(workflowId, "workflowId must not be null");
        records.computeIfAbsent(workflowId, id -> new TargetRecord());
        if (outcomes == null || outcomes.isEmpty()) {
            scriptedOutcomes.remove(workflowId);
        } else {
            scriptedOutcomes.put(workflowId, new ConcurrentLinkedQueue<>(outcomes));
        }
    }

    public void configureExecuteThrowsAfterApply(String workflowId, boolean applyBeforeThrow) {
        Objects.requireNonNull(workflowId, "workflowId must not be null");
        records.computeIfAbsent(workflowId, id -> new TargetRecord());
        executeThrowsAfterApply.put(workflowId, applyBeforeThrow);
    }

    public void configureTransientProbeFailures(String workflowId, int failCount) {
        Objects.requireNonNull(workflowId, "workflowId must not be null");
        records.computeIfAbsent(workflowId, id -> new TargetRecord());
        transientProbeFailures.put(workflowId, new AtomicInteger(Math.max(0, failCount)));
    }

    public void configureTransientCompensateFailures(String workflowId, int failCount) {
        Objects.requireNonNull(workflowId, "workflowId must not be null");
        records.computeIfAbsent(workflowId, id -> new TargetRecord());
        transientCompensateFailures.put(workflowId, new AtomicInteger(Math.max(0, failCount)));
    }

    public void setBeforeExecuteHook(String workflowId, Runnable hook) {
        Objects.requireNonNull(workflowId, "workflowId must not be null");
        records.computeIfAbsent(workflowId, id -> new TargetRecord());
        if (hook == null) {
            onBeforeExecuteHook.remove(workflowId);
        } else {
            onBeforeExecuteHook.put(workflowId, hook);
        }
    }

    public TargetRecord getTargetRecord(String workflowId) {
        Objects.requireNonNull(workflowId, "workflowId must not be null");
        return records.computeIfAbsent(workflowId, id -> new TargetRecord());
    }

    @Override
    public ToolCallResult executeTool(
            String workflowId,
            String actionType,
            String planDescription,
            int version,
            int attempt,
            String idempotencyKey) {
        TargetRecord rec = records.computeIfAbsent(workflowId, id -> new TargetRecord());
        int callNumber = rec.incrementExecuteCalls();

        if (rec.getState() == ExternalState.Applied) {
            throw new IllegalStateException(
                    "SAFETY VIOLATION: executeTool called when external target is already Applied for workflow "
                            + workflowId);
        }

        Runnable hook = onBeforeExecuteHook.remove(workflowId);
        if (hook != null) {
            hook.run();
        }

        long delayMs = executionDelaysMs.getOrDefault(workflowId, 0L);
        if (delayMs > 0L) {
            try {
                Thread.sleep(delayMs);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new RuntimeException("Interrupted during simulated execution delay", e);
            }
        }

        Boolean applyBeforeThrow = executeThrowsAfterApply.get(workflowId);
        if (applyBeforeThrow != null) {
            if (applyBeforeThrow) {
                rec.setState(ExternalState.Applied);
                rec.setAppliedVersion(version);
            }
            throw new RuntimeException("Simulated ambiguous tool timeout/failure");
        }

        ConcurrentLinkedQueue<ToolCallResult> queue = scriptedOutcomes.get(workflowId);
        ToolCallResult scripted = queue != null ? queue.poll() : null;
        if (scripted != null) {
            if (scripted.getOutcome() == ToolCallResult.Outcome.SUCCEEDED
                    || (scripted.getOutcome() == ToolCallResult.Outcome.TIMED_OUT_AMBIGUOUSLY
                            && scripted.isAppliedOnTargetAuditOnly())) {
                rec.setState(ExternalState.Applied);
                rec.setAppliedVersion(version);
            }
            return scripted;
        }

        FaultMode mode = faultModes.getOrDefault(workflowId, FaultMode.NORMAL);
        return switch (mode) {
            case NORMAL -> {
                rec.setState(ExternalState.Applied);
                rec.setAppliedVersion(version);
                yield new ToolCallResult(ToolCallResult.Outcome.SUCCEEDED, true);
            }
            case TIMEOUT_AFTER_APPLY -> {
                rec.setState(ExternalState.Applied);
                rec.setAppliedVersion(version);
                yield new ToolCallResult(ToolCallResult.Outcome.TIMED_OUT_AMBIGUOUSLY, true);
            }
            case TIMEOUT_BEFORE_APPLY ->
                    new ToolCallResult(ToolCallResult.Outcome.TIMED_OUT_AMBIGUOUSLY, false);
            case TIMEOUT_BEFORE_APPLY_THEN_SUCCEED -> {
                if (callNumber == 1) {
                    yield new ToolCallResult(ToolCallResult.Outcome.TIMED_OUT_AMBIGUOUSLY, false);
                }
                rec.setState(ExternalState.Applied);
                rec.setAppliedVersion(version);
                yield new ToolCallResult(ToolCallResult.Outcome.SUCCEEDED, true);
            }
            case FAIL_CLEANLY ->
                    new ToolCallResult(ToolCallResult.Outcome.FAILED_CLEANLY, false);
        };
    }

    @Override
    public boolean probeToolStatus(String workflowId, String idempotencyKey) {
        TargetRecord rec = records.computeIfAbsent(workflowId, id -> new TargetRecord());
        rec.incrementProbeCalls();

        AtomicInteger remainingFailures = transientProbeFailures.get(workflowId);
        if (remainingFailures != null && remainingFailures.getAndDecrement() > 0) {
            throw new RuntimeException("Simulated transient probeToolStatus failure");
        }

        return rec.getState() == ExternalState.Applied;
    }

    @Override
    public void compensateTool(String workflowId, String idempotencyKey) {
        TargetRecord rec = records.computeIfAbsent(workflowId, id -> new TargetRecord());
        rec.incrementCompensateCalls();

        AtomicInteger remainingFailures = transientCompensateFailures.get(workflowId);
        if (remainingFailures != null && remainingFailures.getAndDecrement() > 0) {
            throw new RuntimeException("Simulated transient compensateTool failure");
        }

        if (rec.getState() == ExternalState.Applied) {
            rec.setState(ExternalState.RolledBack);
        }
    }
}
