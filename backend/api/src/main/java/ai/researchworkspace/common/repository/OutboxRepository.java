package ai.researchworkspace.common.repository;

import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.json.JsonMapper;

/**
 * Transactional outbox (blueprint Ch.17.5, ADR-005): a message is written in the same transaction as the state that
 * caused it and published to Redis by the relay afterwards. Delayed rows ({@code available_at}) implement retry backoff.
 * Shared by every module that hands work to Python (agent runs, ingestion); each module relays its own stream.
 */
@Repository
public class OutboxRepository {
    private static final TypeReference<Map<String, Object>> MAP = new TypeReference<>() {};

    public record Pending(long id, String stream, UUID aggregateId, Map<String, Object> payload, int attempts) {}

    private final JdbcClient jdbc;
    private final JsonMapper json;

    public OutboxRepository(JdbcClient jdbc, JsonMapper json) {
        this.jdbc = jdbc;
        this.json = json;
    }

    /** Adds the current W3C {@code traceparent}, if any, so the worker continues the request's trace (Ch.19.8). */
    public void insert(String stream, UUID aggregateId, Map<String, Object> payload, Duration delay) {
        String traceparent = ai.researchworkspace.common.domain.Trace.current();
        if (traceparent != null && !payload.containsKey("traceparent")) {
            payload = new java.util.LinkedHashMap<>(payload);
            payload.put("traceparent", traceparent);
        }
        jdbc.sql("""
                INSERT INTO outbox_events (stream, aggregate_id, payload, available_at)
                VALUES (:s, :a, cast(:p AS jsonb), now() + make_interval(secs => :d))
                """).param("s", stream).param("a", aggregateId).param("p", json.writeValueAsString(payload))
                .param("d", delay.toMillis() / 1000.0).update();
    }

    /** Due, unpublished rows of one stream, locked so that several relays never publish the same row concurrently. */
    public List<Pending> lockDue(String stream, int limit) {
        return jdbc.sql("""
                SELECT id, stream, aggregate_id, payload, publish_attempts FROM outbox_events
                WHERE stream = :s AND published_at IS NULL AND available_at <= now()
                ORDER BY id LIMIT :limit FOR UPDATE SKIP LOCKED
                """).param("s", stream).param("limit", limit)
                .query((rs, i) -> new Pending(rs.getLong("id"), rs.getString("stream"),
                        rs.getObject("aggregate_id", UUID.class), json.readValue(rs.getString("payload"), MAP),
                        rs.getInt("publish_attempts")))
                .list();
    }

    public void markPublished(long id) {
        jdbc.sql("UPDATE outbox_events SET published_at = now(), publish_attempts = publish_attempts + 1 WHERE id = :id")
                .param("id", id).update();
    }

    public void markFailed(long id, Duration retryIn) {
        jdbc.sql("""
                UPDATE outbox_events SET publish_attempts = publish_attempts + 1,
                    available_at = now() + make_interval(secs => :d)
                WHERE id = :id
                """).param("id", id).param("d", retryIn.toMillis() / 1000.0).update();
    }

    /** Unpublished rows of an aggregate (test and diagnostics helper). */
    public int countPending(UUID aggregateId) {
        return jdbc.sql("SELECT count(*) FROM outbox_events WHERE aggregate_id = :a AND published_at IS NULL")
                .param("a", aggregateId).query(Integer.class).single();
    }
}
