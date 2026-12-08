package ai.researchworkspace.execution.repository;

import ai.researchworkspace.common.domain.Cursor;
import ai.researchworkspace.execution.domain.Handoff;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.json.JsonMapper;

/** {@code handoff_requests} (blueprint Ch.14.3, data dictionary). */
@Repository
public class HandoffRepository {
    private static final TypeReference<Map<String, Object>> MAP = new TypeReference<>() {};
    private static final String COLUMNS = """
            h.id, h.project_id, h.source_execution_id, x.agent_id AS source_agent_id, h.needed_capability,
            h.suggested_agent_id, h.reason, h.proposed_input, h.status, h.target_execution_id, h.decided_by,
            h.decided_at, h.created_at""";
    private static final String FROM = " FROM handoff_requests h JOIN agent_executions x ON x.id = h.source_execution_id";

    private final JdbcClient jdbc;
    private final JsonMapper json;

    public HandoffRepository(JdbcClient jdbc, JsonMapper json) {
        this.jdbc = jdbc;
        this.json = json;
    }

    public UUID insert(UUID projectId, UUID sourceExecutionId, String capability, String suggestedAgentId,
                       String reason, Map<String, Object> proposedInput) {
        return jdbc.sql("""
                INSERT INTO handoff_requests (project_id, source_execution_id, needed_capability, suggested_agent_id,
                    reason, proposed_input)
                VALUES (:p, :e, :c, :a, :r, cast(:in AS jsonb))
                RETURNING id
                """).param("p", projectId).param("e", sourceExecutionId).param("c", capability)
                .param("a", suggestedAgentId).param("r", reason).param("in", json.writeValueAsString(proposedInput))
                .query(UUID.class).single();
    }

    public Optional<Handoff> find(UUID projectId, UUID handoffId) {
        return jdbc.sql("SELECT " + COLUMNS + FROM + " WHERE h.project_id = :p AND h.id = :h")
                .param("p", projectId).param("h", handoffId).query(this::handoff).optional();
    }

    /** Locks the row for a decision. */
    public Optional<Handoff> lock(UUID projectId, UUID handoffId) {
        return jdbc.sql("SELECT " + COLUMNS + FROM + " WHERE h.project_id = :p AND h.id = :h FOR UPDATE OF h")
                .param("p", projectId).param("h", handoffId).query(this::handoff).optional();
    }

    public List<Handoff> list(UUID projectId, String status, UUID sourceExecutionId, Cursor after, int size) {
        String sql = "SELECT " + COLUMNS + FROM + " WHERE h.project_id = :p"
                + (status == null ? "" : " AND h.status = :s")
                + (sourceExecutionId == null ? "" : " AND h.source_execution_id = :e")
                + (after == null ? "" : " AND (h.created_at, h.id) < (:at, :id)")
                + " ORDER BY h.created_at DESC, h.id DESC LIMIT :n";
        var spec = jdbc.sql(sql).param("p", projectId).param("n", size + 1);
        if (status != null) {
            spec = spec.param("s", status);
        }
        if (sourceExecutionId != null) {
            spec = spec.param("e", sourceExecutionId);
        }
        if (after != null) {
            spec = spec.param("at", after.at().atOffset(ZoneOffset.UTC)).param("id", after.id());
        }
        return spec.query(this::handoff).list();
    }

    public void accept(UUID handoffId, UUID targetExecutionId, UUID userId) {
        jdbc.sql("""
                UPDATE handoff_requests SET status = 'ACCEPTED', target_execution_id = :t, decided_by = :u,
                    decided_at = now()
                WHERE id = :h AND status = 'PROPOSED'
                """).param("h", handoffId).param("t", targetExecutionId).param("u", userId).update();
    }

    public void decline(UUID handoffId, UUID userId) {
        jdbc.sql("""
                UPDATE handoff_requests SET status = 'DECLINED', decided_by = :u, decided_at = now()
                WHERE id = :h AND status = 'PROPOSED'
                """).param("h", handoffId).param("u", userId).update();
    }

    /** PROPOSED rows created before {@code cutoff} become EXPIRED (Ch.14.3: 14 days). Returns how many. */
    public int expireBefore(Instant cutoff) {
        return jdbc.sql("""
                UPDATE handoff_requests SET status = 'EXPIRED', decided_at = now()
                WHERE status = 'PROPOSED' AND created_at < :cutoff
                """).param("cutoff", cutoff.atOffset(ZoneOffset.UTC)).update();
    }

    private Handoff handoff(ResultSet rs, int i) throws SQLException {
        return new Handoff(rs.getObject("id", UUID.class), rs.getObject("project_id", UUID.class),
                rs.getObject("source_execution_id", UUID.class), rs.getString("source_agent_id"),
                rs.getString("needed_capability"), rs.getString("suggested_agent_id"), rs.getString("reason"),
                json.readValue(rs.getString("proposed_input"), MAP), rs.getString("status"),
                rs.getObject("target_execution_id", UUID.class), rs.getObject("decided_by", UUID.class),
                instant(rs, "decided_at"), instant(rs, "created_at"));
    }

    private static Instant instant(ResultSet rs, String column) throws SQLException {
        OffsetDateTime t = rs.getObject(column, OffsetDateTime.class);
        return t == null ? null : t.toInstant();
    }
}
