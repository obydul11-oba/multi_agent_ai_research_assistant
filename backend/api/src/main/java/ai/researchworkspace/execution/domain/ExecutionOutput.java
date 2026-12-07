package ai.researchworkspace.execution.domain;

import java.time.Instant;
import java.util.Map;
import java.util.UUID;

/** One row of {@code execution_outputs}: the validated output of an execution (Ch.20.7). */
public record ExecutionOutput(
        UUID id,
        UUID executionId,
        String schemaId,
        Map<String, Object> payload,
        String renderedMarkdown,
        Map<String, Object> validationReport,
        String reuseStatus,
        Instant createdAt) {}
