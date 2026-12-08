package ai.researchworkspace.execution.domain;

/** Error codes of the executions API (blueprint Ch.20.7, Ch.13.3, Ch.19.7). */
public final class ExecutionErrorCodes {
    // Public API
    public static final String AGENT_UNAVAILABLE = "AGENT_UNAVAILABLE";
    public static final String PREREQUISITE_MISSING = "PREREQUISITE_MISSING";
    public static final String IDEMPOTENCY_KEY_REUSED = "IDEMPOTENCY_KEY_REUSED";
    public static final String IDEMPOTENCY_KEY_REQUIRED = "IDEMPOTENCY_KEY_REQUIRED";
    public static final String CONCURRENCY_LIMIT = "CONCURRENCY_LIMIT";
    public static final String COST_CAP = "COST_CAP";
    public static final String ALREADY_FINISHED = "ALREADY_FINISHED";
    public static final String NOT_WAITING = "NOT_WAITING";
    public static final String NOT_COMPLETED = "NOT_COMPLETED";
    public static final String NOT_RESUMABLE = "NOT_RESUMABLE";
    /** A handoff that is no longer PROPOSED (accepted, declined or expired; Ch.20.8). */
    public static final String HANDOFF_CLOSED = "HANDOFF_CLOSED";
    /** A handoff whose capability no enabled agent offers, accepted without naming an agent (Ch.27.5). */
    public static final String NO_SUGGESTED_AGENT = "NO_SUGGESTED_AGENT";
    public static final String TOO_MANY_STREAMS = "TOO_MANY_STREAMS";
    public static final String INPUT_INVALID = "INPUT_INVALID";
    // Worker callbacks
    public static final String NOT_CLAIMABLE = "NOT_CLAIMABLE";
    public static final String ATTEMPT_SUPERSEDED = "ATTEMPT_SUPERSEDED";
    public static final String GRANT_INVALID = "GRANT_INVALID";
    /** A document tool asked for a document that is still processing, failed, deleted or unknown (Ch.23.8). */
    public static final String DOCUMENT_NOT_READABLE = "DOCUMENT_NOT_READABLE";
    // Failure codes stored on executions
    public static final String DEADLINE_EXCEEDED = "DEADLINE_EXCEEDED";
    public static final String QUEUE_EXPIRED = "QUEUE_EXPIRED";
    public static final String WAIT_EXPIRED = "WAIT_EXPIRED";
    public static final String WORKER_LOST = "WORKER_LOST";
    public static final String OUTPUT_INVALID = "OUTPUT_INVALID";

    private ExecutionErrorCodes() {}
}
