package ai.researchworkspace.execution.domain;

import java.time.Instant;
import java.util.Map;
import java.util.UUID;

/** One row of {@code agent_executions} (blueprint Appendix B). */
public record Execution(
        UUID id,
        UUID projectId,
        UUID conversationId,
        UUID requestedBy,
        String agentId,
        UUID agentVersionId,
        UUID recommendationId,
        UUID resumedFromId,
        ExecutionStatus status,
        Map<String, Object> input,
        Map<String, Object> pendingQuestion,
        Map<String, Object> userResponse,
        int attemptCount,
        int maxAttempts,
        Instant cancelRequestedAt,
        Instant deadlineAt,
        Instant waitExpiresAt,
        String errorCode,
        String errorMessage,
        long version,
        Instant createdAt,
        Instant queuedAt,
        Instant startedAt,
        Instant finishedAt) {

    public boolean cancelRequested() {
        return cancelRequestedAt != null;
    }
}
