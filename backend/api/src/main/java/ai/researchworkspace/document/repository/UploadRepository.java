package ai.researchworkspace.document.repository;

import ai.researchworkspace.document.domain.PendingUpload;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/** {@code document_uploads} (V4): registered uploads waiting for their completion call. */
@Repository
public class UploadRepository {
    private static final String COLUMNS = "id, project_id, document_id, version_no, object_key, filename, sha256, "
            + "size_bytes, mime_type, requested_by, expires_at, created_at";

    /** An upload to purge: its row and the object that may have been PUT. */
    public record Stale(UUID id, String objectKey) {}

    private final JdbcClient jdbc;

    public UploadRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    public void insert(PendingUpload u) {
        jdbc.sql("""
                INSERT INTO document_uploads (id, project_id, document_id, version_no, object_key, filename, sha256,
                                              size_bytes, mime_type, requested_by, expires_at)
                VALUES (:id, :p, :d, :n, :k, :f, :h, :s, :m, :u, :e)
                """).param("id", u.id()).param("p", u.projectId()).param("d", u.documentId())
                .param("n", u.versionNo()).param("k", u.objectKey()).param("f", u.filename())
                .param("h", u.sha256()).param("s", u.sizeBytes()).param("m", u.mimeType())
                .param("u", u.requestedBy()).param("e", u.expiresAt().atOffset(ZoneOffset.UTC)).update();
    }

    /** The document's incomplete upload, if any (at most one: registering another replaces it). */
    public Optional<PendingUpload> pending(UUID documentId) {
        return jdbc.sql("SELECT " + COLUMNS + " FROM document_uploads WHERE document_id = :d"
                        + " AND completed_at IS NULL ORDER BY created_at DESC LIMIT 1")
                .param("d", documentId).query(UploadRepository::map).optional();
    }

    public void markCompleted(UUID uploadId) {
        jdbc.sql("UPDATE document_uploads SET completed_at = now() WHERE id = :id").param("id", uploadId).update();
    }

    /** Removes the document's incomplete uploads; returns their keys so the caller can delete stray objects. */
    public List<String> deleteIncomplete(UUID documentId) {
        return jdbc.sql("DELETE FROM document_uploads WHERE document_id = :d AND completed_at IS NULL"
                        + " RETURNING object_key")
                .param("d", documentId).query(String.class).list();
    }

    /** Incomplete uploads registered before {@code cutoff} (Ch.27.1: purged after 24 h). */
    public List<Stale> abandoned(Instant cutoff, int limit) {
        return jdbc.sql("SELECT id, object_key FROM document_uploads WHERE completed_at IS NULL AND created_at < :c"
                        + " ORDER BY created_at LIMIT :n FOR UPDATE SKIP LOCKED")
                .param("c", cutoff.atOffset(ZoneOffset.UTC)).param("n", limit)
                .query((rs, i) -> new Stale(rs.getObject("id", UUID.class), rs.getString("object_key"))).list();
    }

    public void delete(UUID uploadId) {
        jdbc.sql("DELETE FROM document_uploads WHERE id = :id").param("id", uploadId).update();
    }

    private static PendingUpload map(ResultSet rs, int i) throws SQLException {
        return new PendingUpload(rs.getObject("id", UUID.class), rs.getObject("project_id", UUID.class),
                rs.getObject("document_id", UUID.class), rs.getInt("version_no"), rs.getString("object_key"),
                rs.getString("filename"), rs.getString("sha256"), rs.getLong("size_bytes"),
                rs.getString("mime_type"), rs.getObject("requested_by", UUID.class),
                DocumentRepository.instant(rs, "expires_at"), DocumentRepository.instant(rs, "created_at"));
    }
}
