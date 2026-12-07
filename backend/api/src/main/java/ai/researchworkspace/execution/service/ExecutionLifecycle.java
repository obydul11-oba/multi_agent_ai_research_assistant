package ai.researchworkspace.execution.service;

import ai.researchworkspace.execution.domain.Execution;
import ai.researchworkspace.execution.domain.ExecutionEvent;
import ai.researchworkspace.execution.domain.ExecutionStatus;
import ai.researchworkspace.execution.domain.RetryPolicy;
import ai.researchworkspace.execution.repository.ExecutionRedis;
import ai.researchworkspace.execution.repository.ExecutionRepository;
import ai.researchworkspace.execution.repository.OutboxRepository;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.random.RandomGenerator;
import org.springframework.stereotype.Component;

/**
 * State transitions shared by the public API, the worker callbacks and the maintenance jobs. Each one is a guarded
 * update plus its {@code execution.status} event, written in the caller's transaction while it holds the row lock.
 */
@Component
class ExecutionLifecycle {
    static final int COMMAND_SCHEMA = 1;

    private final ExecutionRepository executions;
    private final OutboxRepository outbox;
    private final ExecutionEvents events;
    private final RandomGenerator random = RandomGenerator.getDefault();

    ExecutionLifecycle(ExecutionRepository executions, OutboxRepository outbox, ExecutionEvents events) {
        this.executions = executions;
        this.outbox = outbox;
        this.events = events;
    }

    /** Writes the RUN command to the outbox; the relay publishes it after {@code delay} (Ch.11.11 retry management). */
    void enqueueRun(UUID executionId, Duration delay) {
        outbox.insert(ExecutionRedis.COMMAND_STREAM, executionId,
                Map.of("type", "RUN", "executionId", executionId.toString(), "schema", COMMAND_SCHEMA), delay);
    }

    void status(UUID executionId, ExecutionStatus status, Map<String, Object> extra) {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("status", status.name());
        payload.putAll(extra);
        events.append(executionId, ExecutionEvent.STATUS, payload);
    }

    /** CREATED -> QUEUED when the relay publishes (or a fast worker claims first, Ch.19.3). */
    boolean queued(UUID executionId) {
        if (executions.markQueued(executionId, List.of(ExecutionStatus.CREATED))) {
            status(executionId, ExecutionStatus.QUEUED, Map.of());
            return true;
        }
        return false;
    }

    /**
     * Retry or fail after an attempt ended badly (the attempt row is already closed). Cancellation requested in the
     * meantime wins over both.
     */
    ExecutionStatus afterFailedAttempt(Execution e, RetryPolicy.ErrorClass errorClass, String code, String message,
                                       Duration retryAfter, boolean thisWasOutputError) {
        if (e.cancelRequested()) {
            cancel(e);
            return ExecutionStatus.CANCELLED;
        }
        int used = executions.countUsedAttempts(e.id());
        int outputRetries = executions.countOutputFailures(e.id()) - (thisWasOutputError ? 1 : 0);
        if (RetryPolicy.shouldRetry(errorClass, used, e.maxAttempts(), outputRetries)) {
            Duration delay = RetryPolicy.backoff(used, retryAfter, random);
            executions.markQueued(e.id(), List.of(ExecutionStatus.RUNNING));
            enqueueRun(e.id(), delay);
            status(e.id(), ExecutionStatus.QUEUED, Map.of("retry", true, "retryInSeconds", delay.toSeconds(),
                    "lastErrorCode", code));
            return ExecutionStatus.QUEUED;
        }
        fail(e, List.of(ExecutionStatus.RUNNING), code, message);
        return ExecutionStatus.FAILED;
    }

    /** Ends an unfinished execution as FAILED, closing any running attempt. */
    boolean fail(Execution e, List<ExecutionStatus> from, String code, String message) {
        executions.abandonRunning(e.id(), code);
        if (!executions.fail(e.id(), from, code, message)) {
            return false;
        }
        events.append(e.id(), ExecutionEvent.ERROR, Map.of("code", code, "message", message == null ? code : message));
        status(e.id(), ExecutionStatus.FAILED, Map.of("errorCode", code));
        return true;
    }

    boolean cancel(Execution e) {
        executions.abandonRunning(e.id(), "CANCELLED");
        if (!executions.cancel(e.id(), ExecutionStatus.predecessorsOf(ExecutionStatus.CANCELLED))) {
            return false;
        }
        status(e.id(), ExecutionStatus.CANCELLED, Map.of());
        return true;
    }
}
