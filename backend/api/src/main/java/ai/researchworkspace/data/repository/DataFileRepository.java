package ai.researchworkspace.data.repository;

import ai.researchworkspace.data.domain.CsvProfile;
import ai.researchworkspace.data.domain.DataFile;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.json.JsonMapper;

/** Data layer for {@code data_files} (V8, FR-18). */
@Repository
public class DataFileRepository {
    private static final TypeReference<List<CsvProfile.Column>> COLUMNS = new TypeReference<>() {};
    private static final String COLS = "id, project_id, uploaded_by, filename, object_key, size_bytes, sha256, status, "
            + "row_count, delimiter, columns, failure_reason, expires_at, created_at, completed_at";

    private final JdbcClient jdbc;
    private final JsonMapper json;

    public DataFileRepository(JdbcClient jdbc, JsonMapper json) {
        this.jdbc = jdbc;
        this.json = json;
    }

    /** Serialises registrations of one project, so the duplicate and quota checks see each other. */
    public void lockProject(UUID projectId) {
        jdbc.sql("SELECT pg_advisory_xact_lock(hashtextextended(:k, 0))").param("k", "data-files:" + projectId)
                .query((rs, i) -> 1).single();
    }

    public void insertPending(UUID id, UUID projectId, UUID userId, String filename, String objectKey, long sizeBytes,
                              String sha256, Instant expiresAt) {
        jdbc.sql("""
                INSERT INTO data_files (id, project_id, uploaded_by, filename, object_key, size_bytes, sha256, status,
                                        expires_at)
                VALUES (:id, :p, :u, :f, :k, :s, :h, 'PENDING', :e)
                """).param("id", id).param("p", projectId).param("u", userId).param("f", filename)
                .param("k", objectKey).param("s", sizeBytes).param("h", sha256)
                .param("e", OffsetDateTime.ofInstant(expiresAt, ZoneOffset.UTC)).update();
    }

    /** A live (not FAILED) file of the project with this content. */
    public Optional<UUID> findByHash(UUID projectId, String sha256) {
        return jdbc.sql("SELECT id FROM data_files WHERE project_id = :p AND sha256 = :h AND status <> 'FAILED'")
                .param("p", projectId).param("h", sha256).query(UUID.class).optional();
    }

    /** Files that count against the quota: everything but FAILED ones. */
    public int countLive(UUID projectId) {
        return jdbc.sql("SELECT count(*) FROM data_files WHERE project_id = :p AND status <> 'FAILED'")
                .param("p", projectId).query(Integer.class).single();
    }

    public int countReady(UUID projectId) {
        return jdbc.sql("SELECT count(*) FROM data_files WHERE project_id = :p AND status = 'READY'")
                .param("p", projectId).query(Integer.class).single();
    }

    public Optional<DataFile> find(UUID projectId, UUID id) {
        return jdbc.sql("SELECT " + COLS + " FROM data_files WHERE project_id = :p AND id = :id")
                .param("p", projectId).param("id", id).query(this::row).optional();
    }

    public Optional<DataFile> lock(UUID projectId, UUID id) {
        return jdbc.sql("SELECT " + COLS + " FROM data_files WHERE project_id = :p AND id = :id FOR UPDATE")
                .param("p", projectId).param("id", id).query(this::row).optional();
    }

    /** Newest first; at most {@code limit} rows (the per-project cap keeps this small). */
    public List<DataFile> list(UUID projectId, int limit) {
        return jdbc.sql("SELECT " + COLS + " FROM data_files WHERE project_id = :p ORDER BY created_at DESC, id LIMIT :n")
                .param("p", projectId).param("n", limit).query(this::row).list();
    }

    public void markReady(UUID id, CsvProfile.Profile profile, Instant at) {
        jdbc.sql("""
                UPDATE data_files SET status = 'READY', row_count = :r, delimiter = :d, columns = cast(:c AS jsonb),
                                      completed_at = :t
                WHERE id = :id AND status = 'PENDING'
                """).param("id", id).param("r", profile.rowCount()).param("d", String.valueOf(profile.delimiter()))
                .param("c", json.writeValueAsString(profile.columns()))
                .param("t", OffsetDateTime.ofInstant(at, ZoneOffset.UTC)).update();
    }

    public void markFailed(UUID id, String reason, Instant at) {
        jdbc.sql("""
                UPDATE data_files SET status = 'FAILED', failure_reason = :r, completed_at = :t
                WHERE id = :id AND status = 'PENDING'
                """).param("id", id).param("r", reason).param("t", OffsetDateTime.ofInstant(at, ZoneOffset.UTC))
                .update();
    }

    public void delete(UUID id) {
        jdbc.sql("DELETE FROM data_files WHERE id = :id").param("id", id).update();
    }

    /** Whether a run that has not finished names this file as its {@code data_file_id}. */
    public boolean referencedByActiveRun(UUID projectId, UUID id) {
        return jdbc.sql("""
                SELECT EXISTS (SELECT 1 FROM agent_executions
                  WHERE project_id = :p AND status IN ('CREATED','QUEUED','RUNNING','WAITING_FOR_USER')
                    AND input ->> 'data_file_id' = :d)
                """).param("p", projectId).param("d", id.toString()).query(Boolean.class).single();
    }

    /** PENDING files whose upload window and retention passed, locked and skipped by concurrent sweeps. */
    public List<DataFile> abandoned(Instant cutoff, int limit) {
        return jdbc.sql("SELECT " + COLS + " FROM data_files WHERE status = 'PENDING' AND expires_at < :c"
                        + " ORDER BY expires_at LIMIT :n FOR UPDATE SKIP LOCKED")
                .param("c", OffsetDateTime.ofInstant(cutoff, ZoneOffset.UTC)).param("n", limit)
                .query(this::row).list();
    }

    private DataFile row(ResultSet rs, int i) throws SQLException {
        Integer rows = rs.getObject("row_count", Integer.class);
        String delimiter = rs.getString("delimiter");
        return new DataFile(rs.getObject("id", UUID.class), rs.getObject("project_id", UUID.class),
                rs.getObject("uploaded_by", UUID.class), rs.getString("filename"), rs.getString("object_key"),
                rs.getLong("size_bytes"), rs.getString("sha256"), rs.getString("status"), rows,
                delimiter == null || delimiter.isEmpty() ? null : delimiter.charAt(0),
                json.readValue(rs.getString("columns"), COLUMNS), rs.getString("failure_reason"),
                instant(rs, "expires_at"), instant(rs, "created_at"), instant(rs, "completed_at"));
    }

    private static Instant instant(ResultSet rs, String column) throws SQLException {
        OffsetDateTime t = rs.getObject(column, OffsetDateTime.class);
        return t == null ? null : t.toInstant();
    }
}
