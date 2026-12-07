package ai.researchworkspace.document.repository;

import ai.researchworkspace.document.domain.IngestionJob;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/** {@code ingestion_jobs} (Ch.17.3, Ch.22.1). Claims, leases and stage updates arrive with the worker in U10. */
@Repository
public class IngestionJobRepository {
    private final JdbcClient jdbc;

    public IngestionJobRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    public UUID insertQueued(UUID projectId, UUID documentVersionId) {
        return jdbc.sql("""
                INSERT INTO ingestion_jobs (project_id, document_version_id, status) VALUES (:p, :v, 'QUEUED')
                RETURNING id
                """).param("p", projectId).param("v", documentVersionId).query(UUID.class).single();
    }

    public Optional<IngestionJob> latestFor(UUID documentVersionId) {
        return jdbc.sql("""
                SELECT id, document_version_id, status, stage, attempt_count, error_code, created_at, finished_at
                FROM ingestion_jobs WHERE document_version_id = :v ORDER BY created_at DESC, id DESC LIMIT 1
                """).param("v", documentVersionId).query((rs, i) -> new IngestionJob(rs.getObject("id", UUID.class),
                        rs.getObject("document_version_id", UUID.class), rs.getString("status"),
                        rs.getString("stage"), rs.getInt("attempt_count"), rs.getString("error_code"),
                        DocumentRepository.instant(rs, "created_at"), DocumentRepository.instant(rs, "finished_at")))
                .optional();
    }

    /** Whether the job still waits in the queue or runs (the relay skips commands for anything else). */
    public boolean isOpen(UUID jobId) {
        return jdbc.sql("SELECT EXISTS (SELECT 1 FROM ingestion_jobs WHERE id = :j AND status IN ('QUEUED','RUNNING'))")
                .param("j", jobId).query(Boolean.class).single();
    }

    /** Cancels the document's queued or running jobs (DELETE); a running worker learns it on its next callback. */
    public int cancelOpen(UUID projectId, UUID documentId) {
        return jdbc.sql("""
                UPDATE ingestion_jobs j SET status = 'CANCELLED', finished_at = now(), lease_expires_at = NULL
                FROM document_versions v
                WHERE j.project_id = :p AND j.status IN ('QUEUED','RUNNING')
                  AND v.id = j.document_version_id AND v.project_id = :p AND v.document_id = :d
                """).param("p", projectId).param("d", documentId).update();
    }
}
