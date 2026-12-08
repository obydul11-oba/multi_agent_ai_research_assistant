package ai.researchworkspace.document.repository;

import ai.researchworkspace.document.domain.IngestionJob;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/** {@code ingestion_jobs} (Ch.17.3, Ch.22.1): queue state, attempts, leases and stages. */
@Repository
public class IngestionJobRepository {

    /** A job with the version and document it processes, read under the job's row lock. */
    public record JobContext(UUID jobId, String status, String stage, int attemptCount, Instant leaseExpiresAt,
                             UUID projectId, UUID documentId, String filename, String documentStatus,
                             boolean documentDeleted, UUID currentVersionId, Integer currentVersionNo, UUID sourceId,
                             UUID versionId, int versionNo, String objectKey, String sha256, long sizeBytes,
                             String extractedTextKey) {}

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

    // ---- worker protocol ------------------------------------------------------------------------------------------

    public Optional<JobContext> lockContext(UUID jobId) {
        return jdbc.sql("""
                SELECT j.id, j.status, j.stage, j.attempt_count, j.lease_expires_at, d.project_id, d.id AS document_id,
                       d.filename, d.status AS document_status, d.deleted_at IS NOT NULL AS deleted,
                       d.current_version_id, cv.version_no AS current_version_no, d.source_id,
                       v.id AS version_id, v.version_no, v.object_key, v.sha256, v.size_bytes, v.extracted_text_key
                FROM ingestion_jobs j
                JOIN document_versions v ON v.id = j.document_version_id AND v.project_id = j.project_id
                JOIN documents d ON d.id = v.document_id AND d.project_id = j.project_id
                LEFT JOIN document_versions cv ON cv.id = d.current_version_id
                WHERE j.id = :j
                FOR UPDATE OF j
                """).param("j", jobId).query((rs, i) -> new JobContext(rs.getObject("id", UUID.class),
                        rs.getString("status"), rs.getString("stage"), rs.getInt("attempt_count"),
                        DocumentRepository.instant(rs, "lease_expires_at"), rs.getObject("project_id", UUID.class),
                        rs.getObject("document_id", UUID.class), rs.getString("filename"),
                        rs.getString("document_status"), rs.getBoolean("deleted"),
                        rs.getObject("current_version_id", UUID.class), rs.getObject("current_version_no", Integer.class),
                        rs.getObject("source_id", UUID.class), rs.getObject("version_id", UUID.class),
                        rs.getInt("version_no"), rs.getString("object_key"), rs.getString("sha256"),
                        rs.getLong("size_bytes"), rs.getString("extracted_text_key")))
                .optional();
    }

    /** QUEUED (or RUNNING with a lost lease) -> RUNNING with a new attempt and lease. Returns the lease end. */
    public Instant claim(UUID jobId, Duration lease) {
        return jdbc.sql("""
                UPDATE ingestion_jobs SET status = 'RUNNING', attempt_count = attempt_count + 1, error_code = NULL,
                       lease_expires_at = now() + make_interval(secs => :s)
                WHERE id = :j RETURNING lease_expires_at
                """).param("j", jobId).param("s", lease.toSeconds())
                .query((rs, i) -> DocumentRepository.instant(rs, "lease_expires_at")).single();
    }

    /** Renews the lease; records the stage when given. Returns the lease end. */
    public Instant renew(UUID jobId, Duration lease, String stage) {
        return jdbc.sql("""
                UPDATE ingestion_jobs SET lease_expires_at = now() + make_interval(secs => :s),
                       stage = coalesce(:stage, stage)
                WHERE id = :j RETURNING lease_expires_at
                """).param("j", jobId).param("s", lease.toSeconds()).param("stage", stage)
                .query((rs, i) -> DocumentRepository.instant(rs, "lease_expires_at")).single();
    }

    public void finish(UUID jobId, String status, String stage, String errorCode) {
        jdbc.sql("""
                UPDATE ingestion_jobs SET status = :st, stage = coalesce(:stage, stage), error_code = :e,
                       finished_at = now(), lease_expires_at = NULL
                WHERE id = :j
                """).param("j", jobId).param("st", status).param("stage", stage).param("e", errorCode).update();
    }

    /** Back to the queue after a transient failure or a lost lease; the stage is kept so the retry resumes. */
    public void requeue(UUID jobId, String errorCode) {
        jdbc.sql("UPDATE ingestion_jobs SET status = 'QUEUED', error_code = :e, lease_expires_at = NULL WHERE id = :j")
                .param("j", jobId).param("e", errorCode).update();
    }

    /** RUNNING jobs whose lease ended (the worker died or hung). */
    public List<UUID> expiredLeases(int limit) {
        return jdbc.sql("""
                SELECT id FROM ingestion_jobs WHERE status = 'RUNNING' AND lease_expires_at < now()
                ORDER BY lease_expires_at LIMIT :n
                """).param("n", limit).query(UUID.class).list();
    }
}
