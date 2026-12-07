package ai.researchworkspace.execution.repository;

import ai.researchworkspace.execution.domain.ExecutionEvent;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.json.JsonMapper;

/**
 * Data layer for {@code execution_events}: the durable, ordered log that SSE replays (Ch.20.12). Callers append
 * while holding the execution's row lock, so sequence numbers are gap-free and unique.
 */
@Repository
public class ExecutionEventRepository {
    private static final TypeReference<Map<String, Object>> MAP = new TypeReference<>() {};

    private final JdbcClient jdbc;
    private final JsonMapper json;

    public ExecutionEventRepository(JdbcClient jdbc, JsonMapper json) {
        this.jdbc = jdbc;
        this.json = json;
    }

    public int append(UUID executionId, String type, Map<String, Object> payload) {
        return jdbc.sql("""
                INSERT INTO execution_events (execution_id, seq, event_type, payload)
                VALUES (:e, (SELECT coalesce(max(seq), 0) + 1 FROM execution_events WHERE execution_id = :e),
                        :t, cast(:p AS jsonb))
                RETURNING seq
                """).param("e", executionId).param("t", type).param("p", json.writeValueAsString(payload))
                .query(Integer.class).single();
    }

    /** Events with seq greater than {@code afterSeq}, ascending, at most {@code limit}. */
    public List<ExecutionEvent> after(UUID executionId, int afterSeq, int limit) {
        return jdbc.sql("""
                SELECT execution_id, seq, event_type, payload, created_at FROM execution_events
                WHERE execution_id = :e AND seq > :after ORDER BY seq LIMIT :limit
                """).param("e", executionId).param("after", afterSeq).param("limit", limit)
                .query((rs, i) -> new ExecutionEvent(rs.getObject("execution_id", UUID.class), rs.getInt("seq"),
                        rs.getString("event_type"), json.readValue(rs.getString("payload"), MAP),
                        rs.getTimestamp("created_at").toInstant()))
                .list();
    }
}
