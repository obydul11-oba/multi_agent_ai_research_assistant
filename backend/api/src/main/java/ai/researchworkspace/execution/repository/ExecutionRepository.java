package ai.researchworkspace.execution.repository;

import ai.researchworkspace.common.domain.Cursor;
import ai.researchworkspace.execution.domain.Attempt;
import ai.researchworkspace.execution.domain.Execution;
import ai.researchworkspace.execution.domain.ExecutionOutput;
import ai.researchworkspace.execution.domain.ExecutionStatus;
import ai.researchworkspace.execution.domain.ExecutionUsage;
import ai.researchworkspace.execution.domain.ReusableOutput;
import ai.researchworkspace.execution.domain.WorkerReports.ToolLog;
import ai.researchworkspace.execution.domain.WorkerReports.Usage;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.json.JsonMapper;

/**
 * Data layer for {@code agent_executions}, {@code execution_attempts}, {@code execution_outputs},
 * {@code tool_execution_logs} and {@code llm_usage}. Every status change is an UPDATE guarded by the current status
 * (blueprint Ch.13.2), so a late or duplicate message cannot move a finished execution.
 */
@Repository
public class ExecutionRepository {
    private static final TypeReference<Map<String, Object>> MAP = new TypeReference<>() {};
    private static final String COLUMNS = """
            id, project_id, conversation_id, requested_by, agent_id, agent_version_id, recommendation_id,
            resumed_from_id, status, input, pending_question, user_response, attempt_count, max_attempts,
            cancel_requested_at, deadline_at, wait_expires_at, error_code, error_message, version, created_at,
            queued_at, started_at, finished_at""";

    /** Previous execution under the same idempotency key. */
    public record Existing(UUID id, String requestHash, ExecutionStatus status) {}

    /** A RUNNING attempt whose lease has expired. */
    public record ExpiredLease(UUID executionId, int attemptNo) {}

    private final JdbcClient jdbc;
    private final JsonMapper json;

    public ExecutionRepository(JdbcClient jdbc, JsonMapper json) {
        this.jdbc = jdbc;
        this.json = json;
    }

    // ---- start ------------------------------------------------------------------------------------------------

    /** Serialises concurrent starts by one user, closing check-then-insert races (Appendix D). */
    public void lockUser(UUID userId) {
        jdbc.sql("SELECT id FROM users WHERE id = :u FOR UPDATE").param("u", userId).query(UUID.class).single();
    }

    public Optional<Existing> findByIdempotencyKey(UUID userId, String key) {
        return jdbc.sql("""
                SELECT id, request_hash, status FROM agent_executions
                WHERE requested_by = :u AND idempotency_key = :k
                """).param("u", userId).param("k", key)
                .query((rs, i) -> new Existing(rs.getObject("id", UUID.class), rs.getString("request_hash"),
                        ExecutionStatus.valueOf(rs.getString("status"))))
                .optional();
    }

    /** CREATED, QUEUED or RUNNING executions of the user (Ch.13.3 "Per user: 3 active"). */
    public int countActiveForUser(UUID userId) {
        return jdbc.sql("""
                SELECT count(*) FROM agent_executions
                WHERE requested_by = :u AND status IN ('CREATED','QUEUED','RUNNING')
                """).param("u", userId).query(Integer.class).single();
    }

    /** Any unfinished execution in the conversation, waiting ones included (Ch.13.3 "Per conversation: one"). */
    public boolean activeInConversation(UUID conversationId) {
        return jdbc.sql("""
                SELECT EXISTS (SELECT 1 FROM agent_executions WHERE conversation_id = :c
                               AND status IN ('CREATED','QUEUED','RUNNING','WAITING_FOR_USER'))
                """).param("c", conversationId).query(Boolean.class).single();
    }

    /** Model and tool spend of one execution over all its attempts. */
    public ExecutionUsage usage(UUID executionId) {
        return jdbc.sql("""
                SELECT (SELECT count(*) FROM llm_usage WHERE execution_id = :e) AS llm_calls,
                       (SELECT coalesce(sum(input_tokens), 0) FROM llm_usage WHERE execution_id = :e) AS input_tokens,
                       (SELECT coalesce(sum(output_tokens), 0) FROM llm_usage WHERE execution_id = :e) AS output_tokens,
                       (SELECT count(*) FROM tool_execution_logs WHERE execution_id = :e) AS tool_calls,
                       (SELECT coalesce(sum(cost_micro_usd), 0) FROM llm_usage WHERE execution_id = :e)
                     + (SELECT coalesce(sum(cost_micro_usd), 0) FROM tool_execution_logs WHERE execution_id = :e)
                       AS cost
                """).param("e", executionId)
                .query((rs, n) -> new ExecutionUsage(rs.getInt("llm_calls"), rs.getLong("input_tokens"),
                        rs.getLong("output_tokens"), rs.getInt("tool_calls"), rs.getLong("cost")))
                .single();
    }

    /** LLM spend of the user since the start of the current UTC day, in micro-USD. */
    public long costTodayMicroUsd(UUID userId) {
        return jdbc.sql("""
                SELECT coalesce(sum(cost_micro_usd), 0) FROM llm_usage
                WHERE user_id = :u AND created_at >= date_trunc('day', now() AT TIME ZONE 'UTC') AT TIME ZONE 'UTC'
                """).param("u", userId).query(Long.class).single();
    }

    public void insert(UUID id, UUID projectId, UUID conversationId, UUID userId, String agentId, UUID versionId,
                       UUID recommendationId, UUID resumedFromId, Map<String, Object> input, String key,
                       String requestHash, int maxAttempts, Duration deadline) {
        jdbc.sql("""
                INSERT INTO agent_executions (id, project_id, conversation_id, requested_by, agent_id,
                    agent_version_id, recommendation_id, resumed_from_id, status, input, idempotency_key,
                    request_hash, max_attempts, deadline_at)
                VALUES (:id, :p, :c, :u, :a, :v, :r, :resumed, 'CREATED', cast(:input AS jsonb), :k, :h, :m,
                    now() + make_interval(secs => :deadline))
                """)
                .param("id", id).param("p", projectId).param("c", conversationId).param("u", userId)
                .param("a", agentId).param("v", versionId).param("r", recommendationId)
                .param("resumed", resumedFromId).param("input", json.writeValueAsString(input))
                .param("k", key).param("h", requestHash).param("m", maxAttempts)
                .param("deadline", (double) deadline.toSeconds())
                .update();
    }

    /** True if the recommendation is in the project and proposes this agent (Ch.20.6). */
    public boolean recommendationMatches(UUID projectId, UUID recommendationId, String agentId) {
        return jdbc.sql("""
                SELECT EXISTS (SELECT 1 FROM recommendations WHERE project_id = :p AND id = :r AND agent_id = :a)
                """).param("p", projectId).param("r", recommendationId).param("a", agentId)
                .query(Boolean.class).single();
    }

    /** "Selection is recorded automatically when an execution cites the recommendation" (Ch.20.6). */
    public void markRecommendationSelected(UUID projectId, UUID recommendationId) {
        jdbc.sql("""
                UPDATE recommendations SET user_decision = 'SELECTED', decided_at = now()
                WHERE project_id = :p AND id = :r AND user_decision = 'PENDING'
                """).param("p", projectId).param("r", recommendationId).update();
    }

    // ---- reads ------------------------------------------------------------------------------------------------

    public Optional<Execution> find(UUID id) {
        return jdbc.sql("SELECT " + COLUMNS + " FROM agent_executions WHERE id = :id")
                .param("id", id).query(this::map).optional();
    }

    /** Row lock; every state change of one execution happens under it, so events get gap-free sequence numbers. */
    public Optional<Execution> lock(UUID id) {
        return jdbc.sql("SELECT " + COLUMNS + " FROM agent_executions WHERE id = :id FOR UPDATE")
                .param("id", id).query(this::map).optional();
    }

    /** Execution history of a project, keyset by created_at DESC, id DESC; up to {@code limit + 1} rows. */
    public List<Execution> list(UUID projectId, String agentId, ExecutionStatus status, UUID conversationId,
                                Cursor after, int limit) {
        StringBuilder sql = new StringBuilder("SELECT " + COLUMNS + " FROM agent_executions WHERE project_id = :p");
        if (agentId != null) {
            sql.append(" AND agent_id = :a");
        }
        if (conversationId != null) {
            sql.append(" AND conversation_id = :c");
        }
        if (status != null) {
            sql.append(" AND status = :s");
        }
        if (after != null) {
            sql.append(" AND (created_at, id) < (:at, :id)");
        }
        sql.append(" ORDER BY created_at DESC, id DESC LIMIT :limit");
        var spec = jdbc.sql(sql.toString()).param("p", projectId).param("limit", limit + 1);
        if (agentId != null) {
            spec = spec.param("a", agentId);
        }
        if (status != null) {
            spec = spec.param("s", status.name());
        }
        if (conversationId != null) {
            spec = spec.param("c", conversationId);
        }
        if (after != null) {
            spec = spec.param("at", after.at().atOffset(ZoneOffset.UTC)).param("id", after.id());
        }
        return spec.query(this::map).list();
    }

    // ---- transitions (guarded by current status) --------------------------------------------------------------

    private boolean transition(UUID id, Collection<ExecutionStatus> from, ExecutionStatus to, String extraSet,
                               Map<String, Object> params) {
        var spec = jdbc.sql("UPDATE agent_executions SET status = :to, version = version + 1"
                        + (extraSet.isEmpty() ? "" : ", " + extraSet)
                        + " WHERE id = :id AND status = ANY(:from)")
                .param("id", id).param("to", to.name())
                .param("from", from.stream().map(Enum::name).toArray(String[]::new));
        for (var e : params.entrySet()) {
            spec = spec.param(e.getKey(), e.getValue());
        }
        return spec.update() == 1;
    }

    public boolean markQueued(UUID id, Collection<ExecutionStatus> from) {
        return transition(id, from, ExecutionStatus.QUEUED, "queued_at = now()", Map.of());
    }

    public boolean markRunning(UUID id) {
        return transition(id, List.of(ExecutionStatus.QUEUED), ExecutionStatus.RUNNING,
                "attempt_count = attempt_count + 1, started_at = coalesce(started_at, now())", Map.of());
    }

    public boolean markWaiting(UUID id, Map<String, Object> question, Duration waitFor) {
        return transition(id, List.of(ExecutionStatus.RUNNING), ExecutionStatus.WAITING_FOR_USER,
                "pending_question = cast(:q AS jsonb), wait_expires_at = now() + make_interval(secs => :w)",
                Map.of("q", json.writeValueAsString(question), "w", (double) waitFor.toSeconds()));
    }

    /** WAITING_FOR_USER -> QUEUED with the answer; the execution deadline restarts (Ch.13.3). */
    public boolean answer(UUID id, Map<String, Object> response, Duration deadline) {
        return transition(id, List.of(ExecutionStatus.WAITING_FOR_USER), ExecutionStatus.QUEUED,
                "user_response = cast(:r AS jsonb), pending_question = NULL, wait_expires_at = NULL, "
                        + "queued_at = now(), deadline_at = now() + make_interval(secs => :d)",
                Map.of("r", json.writeValueAsString(response), "d", (double) deadline.toSeconds()));
    }

    public boolean complete(UUID id, Map<String, Object> contextManifest) {
        return transition(id, List.of(ExecutionStatus.RUNNING), ExecutionStatus.COMPLETED,
                "context_manifest = cast(:cm AS jsonb), finished_at = now(), pending_question = NULL",
                Map.of("cm", json.writeValueAsString(contextManifest == null ? Map.of() : contextManifest)));
    }

    public boolean fail(UUID id, Collection<ExecutionStatus> from, String code, String message) {
        return transition(id, from, ExecutionStatus.FAILED,
                "error_code = :code, error_message = :msg, finished_at = now()",
                Map.of("code", code, "msg", message == null ? code : message));
    }

    public boolean cancel(UUID id, Collection<ExecutionStatus> from) {
        return transition(id, from, ExecutionStatus.CANCELLED,
                "finished_at = now(), cancel_requested_at = coalesce(cancel_requested_at, now())", Map.of());
    }

    /** RUNNING stays RUNNING; the worker learns of the request from its heartbeat (Ch.13.3). */
    public boolean requestCancel(UUID id) {
        return jdbc.sql("""
                UPDATE agent_executions SET cancel_requested_at = coalesce(cancel_requested_at, now()),
                    version = version + 1
                WHERE id = :id AND status = 'RUNNING'
                """).param("id", id).update() == 1;
    }

    // ---- attempts ---------------------------------------------------------------------------------------------

    public int nextAttemptNo(UUID executionId) {
        return jdbc.sql("SELECT coalesce(max(attempt_no), 0) + 1 FROM execution_attempts WHERE execution_id = :e")
                .param("e", executionId).query(Integer.class).single();
    }

    public void insertAttempt(UUID executionId, int attemptNo, String workerId, Duration lease) {
        jdbc.sql("""
                INSERT INTO execution_attempts (execution_id, attempt_no, status, worker_id, lease_expires_at)
                VALUES (:e, :n, 'RUNNING', :w, now() + make_interval(secs => :l))
                """).param("e", executionId).param("n", attemptNo).param("w", workerId)
                .param("l", (double) lease.toSeconds()).update();
    }

    public Optional<Attempt> attempt(UUID executionId, int attemptNo) {
        return jdbc.sql("""
                SELECT id, execution_id, attempt_no, status, worker_id, lease_expires_at, error_class, error_code
                FROM execution_attempts WHERE execution_id = :e AND attempt_no = :n
                """).param("e", executionId).param("n", attemptNo).query(ExecutionRepository::mapAttempt).optional();
    }

    public boolean hasRunningAttempt(UUID executionId) {
        return jdbc.sql("SELECT EXISTS (SELECT 1 FROM execution_attempts WHERE execution_id = :e AND status = 'RUNNING')")
                .param("e", executionId).query(Boolean.class).single();
    }

    /** Extends the lease of a RUNNING attempt; false if the attempt is no longer running (superseded). */
    public Optional<Instant> renewLease(UUID executionId, int attemptNo, Duration lease) {
        return jdbc.sql("""
                UPDATE execution_attempts SET lease_expires_at = now() + make_interval(secs => :l)
                WHERE execution_id = :e AND attempt_no = :n AND status = 'RUNNING'
                RETURNING lease_expires_at
                """).param("e", executionId).param("n", attemptNo).param("l", (double) lease.toSeconds())
                .query(Timestamp.class).optional().map(Timestamp::toInstant);
    }

    /** Ends a RUNNING attempt; false if it had already ended. */
    public boolean finishAttempt(UUID executionId, int attemptNo, Attempt.Status status, String errorClass,
                                 String errorCode, Map<String, Object> detail) {
        return jdbc.sql("""
                UPDATE execution_attempts SET status = :s, error_class = :c, error_code = :code,
                    error_detail = cast(:d AS jsonb), finished_at = now()
                WHERE execution_id = :e AND attempt_no = :n AND status = 'RUNNING'
                """).param("e", executionId).param("n", attemptNo).param("s", status.name())
                .param("c", errorClass).param("code", errorCode)
                .param("d", detail == null ? null : json.writeValueAsString(detail)).update() == 1;
    }

    /** Ends whatever attempt is RUNNING (used when the Core itself ends an execution). */
    public void abandonRunning(UUID executionId, String errorCode) {
        jdbc.sql("""
                UPDATE execution_attempts SET status = 'ABANDONED', error_code = :code, finished_at = now()
                WHERE execution_id = :e AND status = 'RUNNING'
                """).param("e", executionId).param("code", errorCode).update();
    }

    /** Failed plus abandoned attempts: the budget {@code max_attempts} limits (Ch.13.2 guard). */
    public int countUsedAttempts(UUID executionId) {
        return jdbc.sql("""
                SELECT count(*) FROM execution_attempts WHERE execution_id = :e AND status IN ('FAILED','ABANDONED')
                """).param("e", executionId).query(Integer.class).single();
    }

    public int countOutputFailures(UUID executionId) {
        return jdbc.sql("""
                SELECT count(*) FROM execution_attempts
                WHERE execution_id = :e AND status = 'FAILED' AND error_class = 'OUTPUT'
                """).param("e", executionId).query(Integer.class).single();
    }

    /** RUNNING attempts whose lease has expired (candidates; the reaper re-checks each under the row lock). */
    public List<ExpiredLease> expiredLeases(int limit) {
        return jdbc.sql("""
                SELECT execution_id, attempt_no FROM execution_attempts
                WHERE status = 'RUNNING' AND lease_expires_at < now()
                ORDER BY lease_expires_at LIMIT :limit
                """).param("limit", limit)
                .query((rs, i) -> new ExpiredLease(rs.getObject(1, UUID.class), rs.getInt(2))).list();
    }

    // ---- sweeper queries --------------------------------------------------------------------------------------

    /** Unfinished, not waiting, and past the execution deadline. */
    public List<UUID> pastDeadline(int limit) {
        return ids("""
                SELECT id FROM agent_executions
                WHERE status IN ('CREATED','QUEUED','RUNNING') AND deadline_at < now()
                ORDER BY deadline_at LIMIT :limit
                """, limit, null);
    }

    /** Waiting in the queue (not running, never claimed since queued) for longer than {@code wait}. */
    public List<UUID> queueExpired(Duration wait, int limit) {
        return ids("""
                SELECT e.id FROM agent_executions e
                WHERE e.status IN ('CREATED','QUEUED')
                  AND coalesce(e.queued_at, e.created_at) < now() - make_interval(secs => :w)
                ORDER BY e.created_at LIMIT :limit
                """, limit, wait);
    }

    public List<UUID> waitExpired(int limit) {
        return ids("""
                SELECT id FROM agent_executions WHERE status = 'WAITING_FOR_USER' AND wait_expires_at < now()
                ORDER BY wait_expires_at LIMIT :limit
                """, limit, null);
    }

    /**
     * QUEUED for longer than {@code after}, with no running attempt and no unpublished outbox row: the stream
     * message was probably lost, so it is re-published (Ch.19.3 reconciler).
     */
    public List<UUID> lostInQueue(Duration after, int limit) {
        return ids("""
                SELECT e.id FROM agent_executions e
                WHERE e.status = 'QUEUED' AND e.queued_at < now() - make_interval(secs => :w)
                  AND NOT EXISTS (SELECT 1 FROM execution_attempts a WHERE a.execution_id = e.id
                                  AND a.status = 'RUNNING')
                  AND NOT EXISTS (SELECT 1 FROM outbox_events o WHERE o.aggregate_id = e.id
                                  AND o.published_at IS NULL)
                ORDER BY e.queued_at LIMIT :limit
                """, limit, after);
    }

    /** Pushes queued_at forward after a re-publish, so the reconciler waits another period before trying again. */
    public void touchQueued(UUID id) {
        jdbc.sql("UPDATE agent_executions SET queued_at = now() WHERE id = :id AND status = 'QUEUED'")
                .param("id", id).update();
    }

    private List<UUID> ids(String sql, int limit, Duration window) {
        var spec = jdbc.sql(sql).param("limit", limit);
        if (window != null) {
            spec = spec.param("w", (double) window.toSeconds());
        }
        return spec.query(UUID.class).list();
    }

    // ---- outputs ----------------------------------------------------------------------------------------------

    /** One output per execution (unique constraint); returns the stored output id either way. */
    public UUID insertOutput(UUID projectId, UUID executionId, String schemaId, Map<String, Object> payload,
                             String markdown, Map<String, Object> report) {
        jdbc.sql("""
                INSERT INTO execution_outputs (project_id, execution_id, schema_id, payload, rendered_markdown,
                    validation_report)
                VALUES (:p, :e, :s, cast(:payload AS jsonb), :md, cast(:report AS jsonb))
                ON CONFLICT (execution_id) DO NOTHING
                """).param("p", projectId).param("e", executionId).param("s", schemaId)
                .param("payload", json.writeValueAsString(payload)).param("md", markdown)
                .param("report", json.writeValueAsString(report)).update();
        return jdbc.sql("SELECT id FROM execution_outputs WHERE execution_id = :e").param("e", executionId)
                .query(UUID.class).single();
    }

    public Optional<ExecutionOutput> output(UUID executionId) {
        return jdbc.sql("""
                SELECT id, execution_id, schema_id, payload, rendered_markdown, validation_report, reuse_status,
                       created_at
                FROM execution_outputs WHERE execution_id = :e
                """).param("e", executionId)
                .query((rs, i) -> new ExecutionOutput(rs.getObject("id", UUID.class),
                        rs.getObject("execution_id", UUID.class), rs.getString("schema_id"),
                        json.readValue(rs.getString("payload"), MAP), rs.getString("rendered_markdown"),
                        json.readValue(rs.getString("validation_report"), MAP), rs.getString("reuse_status"),
                        rs.getTimestamp("created_at").toInstant()))
                .optional();
    }

    /** Outputs approved for reuse in the project, newest first; the summary is the output's {@code summary} field. */
    public List<ReusableOutput> approvedOutputs(UUID projectId, int limit) {
        return jdbc.sql("""
                SELECT o.id, o.execution_id, e.agent_id, coalesce(o.payload->>'summary', '') AS summary, o.created_at
                FROM execution_outputs o JOIN agent_executions e ON e.id = o.execution_id
                WHERE o.project_id = :p AND o.reuse_status = 'APPROVED'
                ORDER BY o.created_at DESC LIMIT :n
                """).param("p", projectId).param("n", limit)
                .query((rs, i) -> new ReusableOutput(rs.getObject("id", UUID.class),
                        rs.getObject("execution_id", UUID.class), rs.getString("agent_id"), rs.getString("summary"),
                        rs.getTimestamp("created_at").toInstant()))
                .list();
    }

    public void setReuse(UUID executionId, String reuseStatus, UUID decidedBy) {
        jdbc.sql("""
                UPDATE execution_outputs SET reuse_status = :s, reuse_decided_by = :u, reuse_decided_at = now()
                WHERE execution_id = :e
                """).param("e", executionId).param("s", reuseStatus).param("u", decidedBy).update();
    }

    // ---- worker batches ---------------------------------------------------------------------------------------

    /** Idempotent per (execution, attempt, call_id): a re-sent batch writes nothing twice (Ch.13.3). */
    public void insertToolLogs(UUID executionId, int attemptNo, List<ToolLog> logs) {
        for (ToolLog l : logs) {
            jdbc.sql("""
                    INSERT INTO tool_execution_logs (execution_id, attempt_no, call_id, tool_id, outcome,
                        args_redacted, result_digest, result_summary, latency_ms, cost_micro_usd)
                    VALUES (:e, :n, :call, :tool, :outcome, cast(:args AS jsonb), :digest,
                        cast(:summary AS jsonb), :latency, :cost)
                    ON CONFLICT (execution_id, attempt_no, call_id) DO NOTHING
                    """).param("e", executionId).param("n", attemptNo).param("call", l.callId())
                    .param("tool", l.toolId()).param("outcome", l.outcome())
                    .param("args", json.writeValueAsString(l.argsRedacted() == null ? Map.of() : l.argsRedacted()))
                    .param("digest", l.resultDigest())
                    .param("summary", l.resultSummary() == null ? null : json.writeValueAsString(l.resultSummary()))
                    .param("latency", l.latencyMs()).param("cost", l.costMicroUsd()).update();
        }
    }

    public void insertUsage(UUID executionId, UUID userId, List<Usage> usage) {
        for (Usage u : usage) {
            jdbc.sql("""
                    INSERT INTO llm_usage (execution_id, user_id, purpose, provider, model, input_tokens,
                        cached_tokens, output_tokens, cost_micro_usd, latency_ms)
                    VALUES (:e, :u, :purpose, :provider, :model, :in, :cached, :out, :cost, :latency)
                    """).param("e", executionId).param("u", userId).param("purpose", u.purpose())
                    .param("provider", u.provider()).param("model", u.model()).param("in", u.inputTokens())
                    .param("cached", u.cachedTokens()).param("out", u.outputTokens())
                    .param("cost", u.costMicroUsd()).param("latency", u.latencyMs()).update();
        }
    }

    // ---- mapping ----------------------------------------------------------------------------------------------

    private Execution map(ResultSet rs, int row) throws SQLException {
        return new Execution(
                rs.getObject("id", UUID.class),
                rs.getObject("project_id", UUID.class),
                rs.getObject("conversation_id", UUID.class),
                rs.getObject("requested_by", UUID.class),
                rs.getString("agent_id"),
                rs.getObject("agent_version_id", UUID.class),
                rs.getObject("recommendation_id", UUID.class),
                rs.getObject("resumed_from_id", UUID.class),
                ExecutionStatus.valueOf(rs.getString("status")),
                jsonMap(rs.getString("input")),
                jsonMap(rs.getString("pending_question")),
                jsonMap(rs.getString("user_response")),
                rs.getInt("attempt_count"),
                rs.getInt("max_attempts"),
                instant(rs, "cancel_requested_at"),
                instant(rs, "deadline_at"),
                instant(rs, "wait_expires_at"),
                rs.getString("error_code"),
                rs.getString("error_message"),
                rs.getLong("version"),
                instant(rs, "created_at"),
                instant(rs, "queued_at"),
                instant(rs, "started_at"),
                instant(rs, "finished_at"));
    }

    private Map<String, Object> jsonMap(String value) {
        return value == null ? null : json.readValue(value, MAP);
    }

    private static Attempt mapAttempt(ResultSet rs, int row) throws SQLException {
        return new Attempt(rs.getObject("id", UUID.class), rs.getObject("execution_id", UUID.class),
                rs.getInt("attempt_no"), Attempt.Status.valueOf(rs.getString("status")), rs.getString("worker_id"),
                instant(rs, "lease_expires_at"), rs.getString("error_class"), rs.getString("error_code"));
    }

    private static Instant instant(ResultSet rs, String column) throws SQLException {
        Timestamp t = rs.getTimestamp(column);
        return t == null ? null : t.toInstant();
    }
}
