package ai.researchworkspace.document.repository;

import java.util.Collection;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/** Data layer for {@code documents}. Read-only queries for now; uploads and ingestion arrive in U09/U10. */
@Repository
public class DocumentRepository {
    private final JdbcClient jdbc;

    public DocumentRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    public long countUsable(UUID projectId) {
        return jdbc.sql("""
                SELECT count(*) FROM documents
                WHERE project_id = :p AND deleted_at IS NULL AND status IN ('READY','PARTIAL')
                """).param("p", projectId).query(Long.class).single();
    }

    /** Status of each listed document that exists, is not deleted and belongs to {@code projectId}. */
    public Map<UUID, String> statuses(UUID projectId, Collection<UUID> ids) {
        Map<UUID, String> out = new HashMap<>();
        if (ids.isEmpty()) {
            return out;
        }
        jdbc.sql("""
                SELECT id, status FROM documents
                WHERE project_id = :p AND deleted_at IS NULL AND id = ANY(:ids)
                """).param("p", projectId).param("ids", ids.toArray(UUID[]::new))
                .query((rs, i) -> out.put(rs.getObject("id", UUID.class), rs.getString("status"))).list();
        return out;
    }
}
