package ai.researchworkspace.execution.domain;

import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * Execution quotas and timers (blueprint Ch.13.3), prefix {@code rw.execution}.
 *
 * @param schedulingEnabled     run the outbox relay, reaper and sweeper on timers (tests drive them by hand)
 * @param maxActivePerUser      CREATED, QUEUED or RUNNING executions per user
 * @param dailyCostCapMicroUsd  LLM spend per user per UTC day before new runs get 429 COST_CAP
 * @param lease                 attempt lease; workers renew it every 15 s
 * @param executionDeadline     whole execution including retries; reset when the user answers a question
 * @param queueWait             longest wait in the queue before QUEUE_EXPIRED
 * @param waitForUser           longest wait for an answer before WAIT_EXPIRED
 * @param reconcileAfter        QUEUED without an attempt for this long is re-published (Ch.19.3)
 * @param maxStreamsPerUser     open SSE streams per user before 429 TOO_MANY_STREAMS
 */
@ConfigurationProperties("rw.execution")
public record ExecutionLimits(
        Boolean schedulingEnabled, Integer maxActivePerUser, Long dailyCostCapMicroUsd, Duration lease,
        Duration executionDeadline, Duration queueWait, Duration waitForUser, Duration reconcileAfter,
        Integer maxStreamsPerUser) {

    public ExecutionLimits {
        schedulingEnabled = schedulingEnabled == null || schedulingEnabled;
        maxActivePerUser = maxActivePerUser == null ? 3 : maxActivePerUser;
        dailyCostCapMicroUsd = dailyCostCapMicroUsd == null ? 5_000_000L : dailyCostCapMicroUsd;
        lease = lease == null ? Duration.ofSeconds(60) : lease;
        executionDeadline = executionDeadline == null ? Duration.ofMinutes(30) : executionDeadline;
        queueWait = queueWait == null ? Duration.ofMinutes(15) : queueWait;
        waitForUser = waitForUser == null ? Duration.ofDays(7) : waitForUser;
        reconcileAfter = reconcileAfter == null ? Duration.ofMinutes(2) : reconcileAfter;
        maxStreamsPerUser = maxStreamsPerUser == null ? 5 : maxStreamsPerUser;
    }

    public static ExecutionLimits defaults() {
        return new ExecutionLimits(null, null, null, null, null, null, null, null, null);
    }
}
