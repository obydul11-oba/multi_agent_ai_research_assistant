package ai.researchworkspace.common.repository;

import ai.researchworkspace.common.domain.AuditEvent;
import java.util.List;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import tools.jackson.databind.json.JsonMapper;

/** Data layer for {@code audit_log}. Append-only: there is deliberately no update or delete. */
@Repository
public class AuditRepository {
    private final JdbcClient jdbc;
    private final JsonMapper json;

    public AuditRepository(JdbcClient jdbc, JsonMapper json) {
        this.jdbc = jdbc;
        this.json = json;
    }

    public long insert(AuditEvent e) {
        return jdbc.sql("""
                INSERT INTO audit_log (actor_type, actor_id, project_id, action, target_type, target_id,
                                       outcome, detail, trace_id)
                VALUES (:actorType, :actorId, :projectId, :action, :targetType, :targetId,
                        :outcome, cast(:detail AS jsonb), :traceId)
                RETURNING id
                """)
                .param("actorType", e.actorType().name())
                .param("actorId", e.actorId())
                .param("projectId", e.projectId())
                .param("action", e.action())
                .param("targetType", e.targetType())
                .param("targetId", e.targetId())
                .param("outcome", e.outcome().name())
                .param("detail", json.writeValueAsString(e.detail()))
                .param("traceId", e.traceId() != null ? e.traceId()
                        : ai.researchworkspace.common.domain.Trace.currentTraceId())
                .query(Long.class)
                .single();
    }

    /** Most recent entries for one project, newest first (uses ix_audit_project). */
    public List<String> recentActions(UUID projectId, int limit) {
        return jdbc.sql("""
                SELECT action FROM audit_log WHERE project_id = :p
                ORDER BY occurred_at DESC, id DESC LIMIT :limit
                """)
                .param("p", projectId)
                .param("limit", limit)
                .query(String.class)
                .list();
    }
}
