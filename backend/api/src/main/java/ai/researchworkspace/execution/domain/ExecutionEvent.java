package ai.researchworkspace.execution.domain;

import java.time.Instant;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/** One row of {@code execution_events}; {@code seq} is the SSE event id (Ch.20.12). */
public record ExecutionEvent(UUID executionId, int seq, String type, Map<String, Object> payload, Instant createdAt) {
    public static final String STATUS = "execution.status";
    public static final String STAGE = "execution.stage";
    public static final String TOOL = "execution.tool";
    public static final String QUESTION = "execution.question";
    public static final String HANDOFF_PROPOSED = "handoff.proposed";
    public static final String ERROR = "execution.error";

    /** Event types a worker may report through the events callback; the rest are written by the Core itself. */
    public static final Set<String> WORKER_TYPES = Set.of(STAGE, TOOL);
}
