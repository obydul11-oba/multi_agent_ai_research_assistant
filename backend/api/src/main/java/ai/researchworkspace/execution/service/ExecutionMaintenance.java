package ai.researchworkspace.execution.service;

import ai.researchworkspace.execution.domain.Attempt;
import ai.researchworkspace.execution.domain.Execution;
import ai.researchworkspace.execution.domain.ExecutionErrorCodes;
import ai.researchworkspace.execution.domain.ExecutionLimits;
import ai.researchworkspace.execution.domain.ExecutionStatus;
import ai.researchworkspace.execution.domain.RetryPolicy.ErrorClass;
import ai.researchworkspace.execution.repository.ExecutionRedis;
import ai.researchworkspace.execution.repository.ExecutionRepository;
import ai.researchworkspace.common.repository.OutboxRepository;
import ai.researchworkspace.common.repository.StreamPublisher;
import java.time.Clock;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Background work of the Execution Manager (Ch.11.11 "Monitoring", Ch.13.3, Ch.19.3): the outbox relay, the lease
 * reaper, the deadline sweeper and the queue reconciler. Each pass is safe to run on several instances at once:
 * outbox rows are taken with SKIP LOCKED, and every execution is handled in its own transaction under its row lock,
 * re-checking the condition first.
 */
@Service
public class ExecutionMaintenance {
    private static final Logger log = LoggerFactory.getLogger(ExecutionMaintenance.class);
    private static final int BATCH = 50;

    private final OutboxRepository outbox;
    private final ExecutionRepository executions;
    private final StreamPublisher streams;
    private final ExecutionLifecycle lifecycle;
    private final ExecutionLimits limits;
    private final TransactionTemplate tx;
    private final Clock clock;

    public ExecutionMaintenance(OutboxRepository outbox, ExecutionRepository executions, StreamPublisher streams,
                                ExecutionLifecycle lifecycle, ExecutionLimits limits,
                                PlatformTransactionManager transactions, Clock clock) {
        this.outbox = outbox;
        this.executions = executions;
        this.streams = streams;
        this.lifecycle = lifecycle;
        this.limits = limits;
        this.tx = new TransactionTemplate(transactions);
        this.clock = clock;
    }

    /**
     * Publishes due outbox rows to their Redis stream, then marks RUN targets QUEUED (publish first, Ch.19.3).
     * Returns the number published. A failed XADD is retried later with backoff.
     */
    public int relayOnce() {
        Integer n = tx.execute(status -> {
            int published = 0;
            for (OutboxRepository.Pending p : outbox.lockDue(ExecutionRedis.COMMAND_STREAM, BATCH)) {
                Execution e = executions.find(p.aggregateId()).orElse(null);
                if (e == null || e.status().terminal()) {
                    outbox.markPublished(p.id());   // nothing to run any more
                    continue;
                }
                try {
                    Map<String, String> fields = new LinkedHashMap<>();
                    p.payload().forEach((k, v) -> fields.put(k, String.valueOf(v)));
                    streams.publish(p.stream(), fields);
                } catch (RuntimeException ex) {
                    log.warn("outbox publish failed for row {}: {}", p.id(), ex.toString());
                    outbox.markFailed(p.id(), Duration.ofSeconds(Math.min(60, 1L << Math.min(p.attempts(), 6))));
                    continue;
                }
                outbox.markPublished(p.id());
                if (e.status() == ExecutionStatus.CREATED) {
                    executions.lock(e.id());
                    lifecycle.queued(e.id());
                }
                published++;
            }
            return published;
        });
        return n == null ? 0 : n;
    }

    /** Abandons attempts whose lease expired (worker died) and re-queues or fails their executions (Ch.19.7). */
    public int reapOnce() {
        int done = 0;
        for (ExecutionRepository.ExpiredLease lease : executions.expiredLeases(BATCH)) {
            Boolean acted = tx.execute(status -> {
                Execution e = executions.lock(lease.executionId()).orElse(null);
                Attempt a = executions.attempt(lease.executionId(), lease.attemptNo()).orElse(null);
                if (e == null || a == null || a.status() != Attempt.Status.RUNNING
                        || !a.leaseExpiresAt().isBefore(clock.instant())) {
                    return false;
                }
                executions.finishAttempt(e.id(), a.attemptNo(), Attempt.Status.ABANDONED, ErrorClass.TRANSIENT.name(),
                        ExecutionErrorCodes.WORKER_LOST, Map.of("workerId", a.workerId()));
                if (e.status() == ExecutionStatus.RUNNING) {
                    lifecycle.afterFailedAttempt(e, ErrorClass.TRANSIENT, ExecutionErrorCodes.WORKER_LOST,
                            "The worker stopped responding", null, false);
                }
                return true;
            });
            done += Boolean.TRUE.equals(acted) ? 1 : 0;
        }
        return done;
    }

    /** Fails executions past their deadline, queue wait or answer wait (Ch.13.3 timeouts table). */
    public int sweepOnce() {
        int done = 0;
        for (UUID id : executions.pastDeadline(BATCH)) {
            done += end(id, List.of(ExecutionStatus.CREATED, ExecutionStatus.QUEUED, ExecutionStatus.RUNNING),
                    e -> e.deadlineAt() != null && e.deadlineAt().isBefore(clock.instant()),
                    ExecutionErrorCodes.DEADLINE_EXCEEDED, "The execution ran past its deadline");
        }
        for (UUID id : executions.queueExpired(limits.queueWait(), BATCH)) {
            done += end(id, List.of(ExecutionStatus.CREATED, ExecutionStatus.QUEUED), e -> true,
                    ExecutionErrorCodes.QUEUE_EXPIRED, "No worker picked up the execution in time");
        }
        for (UUID id : executions.waitExpired(BATCH)) {
            done += end(id, List.of(ExecutionStatus.WAITING_FOR_USER),
                    e -> e.waitExpiresAt() != null && e.waitExpiresAt().isBefore(clock.instant()),
                    ExecutionErrorCodes.WAIT_EXPIRED, "The question was not answered in time");
        }
        return done;
    }

    /** Re-publishes QUEUED executions whose stream message was probably lost (Ch.19.3 reconciler). */
    public int reconcileOnce() {
        int done = 0;
        for (UUID id : executions.lostInQueue(limits.reconcileAfter(), BATCH)) {
            Boolean acted = tx.execute(status -> {
                Execution e = executions.lock(id).orElse(null);
                if (e == null || e.status() != ExecutionStatus.QUEUED || executions.hasRunningAttempt(id)
                        || outbox.countPending(id) > 0) {
                    return false;
                }
                lifecycle.enqueueRun(id, Duration.ZERO);
                executions.touchQueued(id);
                return true;
            });
            done += Boolean.TRUE.equals(acted) ? 1 : 0;
        }
        return done;
    }

    private int end(UUID id, List<ExecutionStatus> from, java.util.function.Predicate<Execution> stillDue,
                    String code, String message) {
        Boolean acted = tx.execute(status -> {
            Execution e = executions.lock(id).orElse(null);
            if (e == null || !from.contains(e.status()) || !stillDue.test(e)) {
                return false;
            }
            return lifecycle.fail(e, from, code, message);
        });
        return Boolean.TRUE.equals(acted) ? 1 : 0;
    }
}
