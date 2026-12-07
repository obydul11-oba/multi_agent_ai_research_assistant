package ai.researchworkspace.execution.domain;

import java.time.Instant;
import java.util.UUID;

/** One row of {@code execution_attempts}. The attempt number is the fencing token (Ch.13.3). */
public record Attempt(UUID id, UUID executionId, int attemptNo, Status status, String workerId,
                      Instant leaseExpiresAt, String errorClass, String errorCode) {
    public enum Status { RUNNING, SUSPENDED, SUCCEEDED, FAILED, CANCELLED, ABANDONED }
}
