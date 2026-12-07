package ai.researchworkspace.knowledge.repository;

import java.util.Collection;
import java.util.HashSet;
import java.util.Set;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/** Data layer for the Knowledge Hub tables. Read-only checks for now; the hub itself arrives in U11. */
@Repository
public class KnowledgeRepository {
    private final JdbcClient jdbc;

    public KnowledgeRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    public long approvedFindings(UUID projectId) {
        return jdbc.sql("SELECT count(*) FROM research_findings WHERE project_id = :p AND review_status = 'APPROVED'")
                .param("p", projectId).query(Long.class).single();
    }

    /** The subset of {@code chunkIds} that are chunks of this project. */
    public Set<UUID> chunksInProject(UUID projectId, Collection<UUID> chunkIds) {
        if (chunkIds.isEmpty()) {
            return Set.of();
        }
        return new HashSet<>(jdbc.sql("SELECT id FROM document_chunks WHERE project_id = :p AND id = ANY(:ids)")
                .param("p", projectId).param("ids", chunkIds.toArray(UUID[]::new)).query(UUID.class).list());
    }
}
