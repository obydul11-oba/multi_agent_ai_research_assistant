package ai.researchworkspace.document.repository;

import ai.researchworkspace.common.domain.Cursor;
import ai.researchworkspace.document.domain.Document;
import ai.researchworkspace.document.domain.DocumentStatus;
import ai.researchworkspace.document.domain.DocumentSummary;
import ai.researchworkspace.document.domain.DocumentVersion;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.json.JsonMapper;

/**
 * Data layer for {@code documents} and {@code document_versions} (Ch.17.3). "Live" means not deleted: a document in
 * DELETING has {@code deleted_at} set and is invisible to every read except the purge pass.
 */
@Repository
public class DocumentRepository {
    private static final TypeReference<Map<String, Object>> MAP = new TypeReference<>() {};
    private static final String DOC_COLUMNS =
            "id, project_id, uploaded_by, source_id, filename, current_version_id, status, created_at";
    private static final String VERSION_COLUMNS = "id, document_id, version_no, object_key, sha256, size_bytes, "
            + "mime_type, page_count, quality_report, created_at";

    /** Document count and stored bytes of a project, for the quota (versions plus pending uploads). */
    public record Usage(long documents, long bytes) {}

    private final JdbcClient jdbc;
    private final JsonMapper json;

    public DocumentRepository(JdbcClient jdbc, JsonMapper json) {
        this.jdbc = jdbc;
        this.json = json;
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

    // ---- documents ------------------------------------------------------------------------------------------------

    public void insert(UUID id, UUID projectId, UUID uploadedBy, String filename) {
        jdbc.sql("""
                INSERT INTO documents (id, project_id, uploaded_by, filename, status)
                VALUES (:id, :p, :u, :f, 'PENDING_UPLOAD')
                """).param("id", id).param("p", projectId).param("u", uploadedBy).param("f", filename).update();
    }

    public Optional<Document> find(UUID projectId, UUID documentId) {
        return jdbc.sql("SELECT " + DOC_COLUMNS + " FROM documents WHERE project_id = :p AND id = :d"
                        + " AND deleted_at IS NULL")
                .param("p", projectId).param("d", documentId).query(DocumentRepository::document).optional();
    }

    /** As {@link #find}, holding the row lock until the transaction ends (register, complete, delete). */
    public Optional<Document> lock(UUID projectId, UUID documentId) {
        return jdbc.sql("SELECT " + DOC_COLUMNS + " FROM documents WHERE project_id = :p AND id = :d"
                        + " AND deleted_at IS NULL FOR UPDATE")
                .param("p", projectId).param("d", documentId).query(DocumentRepository::document).optional();
    }

    /** Keyset page ordered by created_at DESC, id DESC, with the current version; returns up to {@code limit + 1}. */
    public List<DocumentSummary> list(UUID projectId, Cursor after, int limit) {
        String sql = """
                SELECT d.id, d.filename, d.status, d.created_at, v.version_no, v.size_bytes, v.page_count,
                       CASE WHEN jsonb_typeof(v.quality_report->'warnings') = 'array'
                            THEN jsonb_array_length(v.quality_report->'warnings') ELSE 0 END AS warning_count
                FROM documents d
                LEFT JOIN document_versions v ON v.id = d.current_version_id AND v.project_id = d.project_id
                WHERE d.project_id = :p AND d.deleted_at IS NULL
                """ + (after == null ? "" : " AND (d.created_at, d.id) < (:at, :id)")
                + " ORDER BY d.created_at DESC, d.id DESC LIMIT :limit";
        var spec = jdbc.sql(sql).param("p", projectId).param("limit", limit + 1);
        if (after != null) {
            spec = spec.param("at", after.at().atOffset(ZoneOffset.UTC)).param("id", after.id());
        }
        return spec.query((rs, i) -> new DocumentSummary(rs.getObject("id", UUID.class), rs.getString("filename"),
                DocumentStatus.valueOf(rs.getString("status")), rs.getObject("version_no", Integer.class),
                rs.getObject("size_bytes", Long.class), rs.getObject("page_count", Integer.class),
                rs.getInt("warning_count"), instant(rs, "created_at"))).list();
    }

    public Usage usage(UUID projectId) {
        return jdbc.sql("""
                SELECT (SELECT count(*) FROM documents WHERE project_id = :p AND deleted_at IS NULL) AS docs,
                       (SELECT coalesce(sum(v.size_bytes), 0) FROM document_versions v
                          JOIN documents d ON d.id = v.document_id AND d.project_id = :p AND d.deleted_at IS NULL
                         WHERE v.project_id = :p)
                     + (SELECT coalesce(sum(u.size_bytes), 0) FROM document_uploads u
                          JOIN documents d ON d.id = u.document_id AND d.project_id = :p AND d.deleted_at IS NULL
                         WHERE u.project_id = :p AND u.completed_at IS NULL) AS bytes
                """).param("p", projectId)
                .query((rs, i) -> new Usage(rs.getLong("docs"), rs.getLong("bytes"))).single();
    }

    /** A live document of the project that already holds (or is receiving) a file with this SHA-256. */
    public Optional<UUID> findByHash(UUID projectId, String sha256) {
        return jdbc.sql("""
                SELECT d.id FROM documents d
                WHERE d.project_id = :p AND d.deleted_at IS NULL AND (
                  EXISTS (SELECT 1 FROM document_versions v
                          WHERE v.project_id = :p AND v.document_id = d.id AND v.sha256 = :h)
                  OR EXISTS (SELECT 1 FROM document_uploads u
                             WHERE u.project_id = :p AND u.document_id = d.id AND u.sha256 = :h
                               AND u.completed_at IS NULL))
                ORDER BY d.created_at LIMIT 1
                """).param("p", projectId).param("h", sha256).query(UUID.class).optional();
    }

    public void setStatus(UUID documentId, DocumentStatus status) {
        jdbc.sql("UPDATE documents SET status = :s WHERE id = :d")
                .param("s", status.name()).param("d", documentId).update();
    }

    public void setSource(UUID documentId, UUID sourceId) {
        jdbc.sql("UPDATE documents SET source_id = :s WHERE id = :d")
                .param("s", sourceId).param("d", documentId).update();
    }

    /** Serialises registrations in one project, so the duplicate and quota checks cannot race. */
    public void lockProjectUploads(UUID projectId) {
        jdbc.sql("SELECT pg_advisory_xact_lock(hashtextextended(:k, 0))").param("k", "uploads:" + projectId)
                .query((rs, i) -> 1).single();
    }

    /** DELETE, first step: invisible at once (Ch.20.10 "Remove from retrieval at once"). */
    public void markDeleting(UUID documentId) {
        jdbc.sql("UPDATE documents SET status = 'DELETING', deleted_at = now() WHERE id = :d")
                .param("d", documentId).update();
    }

    /** Takes every chunk of the document out of retrieval. */
    public int deactivateChunks(UUID projectId, UUID documentId) {
        return jdbc.sql("""
                UPDATE document_chunks c SET active = false
                FROM document_versions v
                WHERE c.project_id = :p AND c.active AND v.id = c.document_version_id AND v.project_id = :p
                  AND v.document_id = :d
                """).param("p", projectId).param("d", documentId).update();
    }

    /**
     * Whether a run that has not reached a terminal status names this document in its input ({@code document_ids}
     * or {@code document_id}, as the worker scopes retrieval). Runs over the whole project do not block: deleted
     * documents simply drop out of their retrieval.
     */
    public boolean referencedByActiveRun(UUID projectId, UUID documentId) {
        return jdbc.sql("""
                SELECT EXISTS (SELECT 1 FROM agent_executions
                  WHERE project_id = :p AND status IN ('CREATED','QUEUED','RUNNING','WAITING_FOR_USER')
                    AND (input -> 'document_ids' @> jsonb_build_array(cast(:d AS text)) OR input ->> 'document_id' = :d))
                """).param("p", projectId).param("d", documentId.toString()).query(Boolean.class).single();
    }

    /** Documents in DELETING, oldest first, locked and skipped by concurrent purge passes. */
    public List<Document> lockDeleting(int limit) {
        return jdbc.sql("SELECT " + DOC_COLUMNS + " FROM documents WHERE status = 'DELETING'"
                        + " ORDER BY deleted_at LIMIT :n FOR UPDATE SKIP LOCKED")
                .param("n", limit).query(DocumentRepository::document).list();
    }

    /** Removes the row; versions, chunks, embeddings, jobs and uploads cascade (Ch.17.8). */
    public boolean hardDelete(UUID projectId, UUID documentId) {
        return jdbc.sql("DELETE FROM documents WHERE project_id = :p AND id = :d")
                .param("p", projectId).param("d", documentId).update() == 1;
    }

    /** PENDING_UPLOAD documents with no verified version, registered before {@code cutoff} (Ch.27.1: 24 h). */
    public List<Document> abandoned(Instant cutoff, int limit) {
        return jdbc.sql("SELECT " + DOC_COLUMNS + " FROM documents d WHERE status = 'PENDING_UPLOAD'"
                        + " AND created_at < :c AND NOT EXISTS (SELECT 1 FROM document_versions v"
                        + " WHERE v.document_id = d.id) ORDER BY created_at LIMIT :n FOR UPDATE SKIP LOCKED")
                .param("c", cutoff.atOffset(ZoneOffset.UTC)).param("n", limit)
                .query(DocumentRepository::document).list();
    }

    /**
     * Every object key of the document: verified versions, their saved extractions (also the conventional key, in
     * case a worker saved one and died before reporting it) and uploads, completed or not.
     */
    public List<String> objectKeys(UUID documentId) {
        return jdbc.sql("""
                SELECT object_key FROM document_versions WHERE document_id = :d
                UNION SELECT extracted_text_key FROM document_versions WHERE document_id = :d
                                                                         AND extracted_text_key IS NOT NULL
                UNION SELECT regexp_replace(object_key, '\\.pdf$', '.extract.json') FROM document_versions
                      WHERE document_id = :d
                UNION SELECT object_key FROM document_uploads WHERE document_id = :d
                """).param("d", documentId).query(String.class).list();
    }

    // ---- ingestion results ----------------------------------------------------------------------------------------

    public void setExtractedTextKey(UUID versionId, String key) {
        jdbc.sql("UPDATE document_versions SET extracted_text_key = :k WHERE id = :v")
                .param("k", key).param("v", versionId).update();
    }

    /** Page count, quality report, extracted metadata and pipeline version of a processed version (Ch.22.1). */
    public void recordProcessing(UUID versionId, Integer pageCount, Map<String, Object> qualityReport,
                                 Map<String, Object> metadata, String pipelineVersion) {
        jdbc.sql("""
                UPDATE document_versions SET page_count = :n, quality_report = cast(:q AS jsonb),
                       extracted_metadata = cast(:m AS jsonb), pipeline_version = :pv
                WHERE id = :v
                """).param("v", versionId).param("n", pageCount)
                .param("q", json.writeValueAsString(qualityReport == null ? Map.of() : qualityReport))
                .param("m", json.writeValueAsString(metadata == null ? Map.of() : metadata))
                .param("pv", pipelineVersion).update();
    }

    public void setCurrentVersion(UUID documentId, UUID versionId, DocumentStatus status) {
        jdbc.sql("UPDATE documents SET current_version_id = :v, status = :s WHERE id = :d")
                .param("v", versionId).param("s", status.name()).param("d", documentId).update();
    }

    // ---- versions -------------------------------------------------------------------------------------------------

    /** The next version number, counting verified versions (pending uploads are replaced, not counted). */
    public int nextVersionNo(UUID documentId) {
        return jdbc.sql("SELECT coalesce(max(version_no), 0) + 1 FROM document_versions WHERE document_id = :d")
                .param("d", documentId).query(Integer.class).single();
    }

    public UUID insertVersion(UUID projectId, UUID documentId, int versionNo, String objectKey, String sha256,
                              long sizeBytes, String mimeType) {
        return jdbc.sql("""
                INSERT INTO document_versions (project_id, document_id, version_no, object_key, sha256, size_bytes,
                                               mime_type)
                VALUES (:p, :d, :n, :k, :h, :s, :m) RETURNING id
                """).param("p", projectId).param("d", documentId).param("n", versionNo).param("k", objectKey)
                .param("h", sha256).param("s", sizeBytes).param("m", mimeType).query(UUID.class).single();
    }

    public Optional<DocumentVersion> version(UUID projectId, UUID documentId, int versionNo) {
        return jdbc.sql("SELECT " + VERSION_COLUMNS + " FROM document_versions"
                        + " WHERE project_id = :p AND document_id = :d AND version_no = :n")
                .param("p", projectId).param("d", documentId).param("n", versionNo).query(this::version).optional();
    }

    public Optional<DocumentVersion> versionById(UUID projectId, UUID versionId) {
        return jdbc.sql("SELECT " + VERSION_COLUMNS + " FROM document_versions WHERE project_id = :p AND id = :v")
                .param("p", projectId).param("v", versionId).query(this::version).optional();
    }

    /** The highest verified version, which is the one being processed or the current one. */
    public Optional<DocumentVersion> latestVersion(UUID projectId, UUID documentId) {
        return jdbc.sql("SELECT " + VERSION_COLUMNS + " FROM document_versions"
                        + " WHERE project_id = :p AND document_id = :d ORDER BY version_no DESC LIMIT 1")
                .param("p", projectId).param("d", documentId).query(this::version).optional();
    }

    private DocumentVersion version(ResultSet rs, int i) throws SQLException {
        return new DocumentVersion(rs.getObject("id", UUID.class), rs.getObject("document_id", UUID.class),
                rs.getInt("version_no"), rs.getString("object_key"), rs.getString("sha256"),
                rs.getLong("size_bytes"), rs.getString("mime_type"), rs.getObject("page_count", Integer.class),
                json.readValue(rs.getString("quality_report"), MAP), instant(rs, "created_at"));
    }

    private static Document document(ResultSet rs, int i) throws SQLException {
        return new Document(rs.getObject("id", UUID.class), rs.getObject("project_id", UUID.class),
                rs.getObject("uploaded_by", UUID.class), rs.getObject("source_id", UUID.class),
                rs.getString("filename"), rs.getObject("current_version_id", UUID.class),
                DocumentStatus.valueOf(rs.getString("status")), instant(rs, "created_at"));
    }

    static Instant instant(ResultSet rs, String column) throws SQLException {
        OffsetDateTime t = rs.getObject(column, OffsetDateTime.class);
        return t == null ? null : t.toInstant();
    }
}
