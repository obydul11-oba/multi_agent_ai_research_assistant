package ai.researchworkspace.execution.domain;

import java.time.Instant;
import java.util.UUID;

/** An output a member approved for reuse, offered to later executions as context (blueprint Ch.8.2, Ch.15.2). */
public record ReusableOutput(UUID outputId, UUID executionId, String agentId, String summary, Instant createdAt) {}
