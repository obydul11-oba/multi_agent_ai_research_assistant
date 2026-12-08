package ai.researchworkspace.document.repository;

import ai.researchworkspace.document.domain.ChunkInput;
import ai.researchworkspace.document.domain.ChunkView;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.stream.Collectors;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import tools.jackson.databind.json.JsonMapper;

/**
 * {@code document_chunks} and {@code chunk_embeddings} (Ch.15.3 steps 5-6, Ch.22.1 "Storage and indexing"). Batches
 * are written inactive and idempotently by ordinal; one transaction at completion activates a version.
 */
@Repository
public class ChunkRepository {
    /** How far an earlier attempt got: chunks 0..count-1 stored, all embedded with {@code model} (or null). */
    public record Stored(int count, String model) {}

    private final JdbcClient jdbc;
    private final JsonMapper json;

    public ChunkRepository(JdbcClient jdbc, JsonMapper json) {
        this.jdbc = jdbc;
        this.json = json;
    }

    /** A passage of a document in the project that is not deleted, with its document and version. */
    public Optional<ChunkView> find(UUID projectId, UUID chunkId) {
        return jdbc.sql("""
                SELECT c.id, v.document_id, d.filename, v.version_no, c.chunk_type, c.section_path, c.page_start,
                       c.page_end, c.content, c.active
                FROM document_chunks c
                JOIN document_versions v ON v.id = c.document_version_id AND v.project_id = c.project_id
                JOIN documents d ON d.id = v.document_id AND d.project_id = c.project_id AND d.deleted_at IS NULL
                WHERE c.project_id = :p AND c.id = :c
                """).param("p", projectId).param("c", chunkId)
                .query((rs, i) -> new ChunkView(rs.getObject("id", UUID.class), rs.getObject("document_id", UUID.class),
                        rs.getString("filename"), rs.getInt("version_no"), rs.getString("chunk_type"),
                        rs.getString("section_path"), rs.getInt("page_start"), rs.getInt("page_end"),
                        rs.getString("content"), rs.getBoolean("active")))
                .optional();
    }

    /** Inserts or replaces the chunk at its ordinal (inactive) and its vector for {@code model}. */
    public void upsert(UUID projectId, UUID versionId, ChunkInput c, String model) {
        UUID id = jdbc.sql("""
                INSERT INTO document_chunks (project_id, document_version_id, ordinal, chunk_type, section_path,
                                             page_start, page_end, content, token_count, locator, active)
                VALUES (:p, :v, :o, :t, :s, :ps, :pe, :c, :tc, cast(:l AS jsonb), false)
                ON CONFLICT (document_version_id, ordinal) DO UPDATE SET
                  chunk_type = excluded.chunk_type, section_path = excluded.section_path,
                  page_start = excluded.page_start, page_end = excluded.page_end, content = excluded.content,
                  token_count = excluded.token_count, locator = excluded.locator, active = false
                RETURNING id
                """).param("p", projectId).param("v", versionId).param("o", c.ordinal()).param("t", c.chunkType())
                .param("s", c.sectionPath()).param("ps", c.pageStart()).param("pe", c.pageEnd())
                .param("c", c.content()).param("tc", c.tokenCount())
                .param("l", json.writeValueAsString(c.locator() == null ? java.util.Map.of() : c.locator()))
                .query(UUID.class).single();
        jdbc.sql("""
                INSERT INTO chunk_embeddings (chunk_id, project_id, embedding_model, embedding)
                VALUES (:c, :p, :m, cast(:e AS vector))
                ON CONFLICT (chunk_id, embedding_model) DO UPDATE SET embedding = excluded.embedding, created_at = now()
                """).param("c", id).param("p", projectId).param("m", model).param("e", vector(c.embedding())).update();
    }

    /** The contiguous prefix of stored chunks and the model all of them are embedded with. */
    public Stored stored(UUID versionId) {
        record Row(int count, int max) {}
        Row r = jdbc.sql("SELECT count(*)::int AS n, coalesce(max(ordinal), -1) AS m FROM document_chunks"
                        + " WHERE document_version_id = :v")
                .param("v", versionId).query((rs, i) -> new Row(rs.getInt("n"), rs.getInt("m"))).single();
        if (r.count() == 0 || r.count() != r.max() + 1) {
            return new Stored(0, null);
        }
        Optional<String> model = jdbc.sql("""
                SELECT e.embedding_model FROM chunk_embeddings e
                JOIN document_chunks c ON c.id = e.chunk_id WHERE c.document_version_id = :v
                GROUP BY e.embedding_model HAVING count(*) = :n ORDER BY max(e.created_at) DESC LIMIT 1
                """).param("v", versionId).param("n", r.count()).query(String.class).optional();
        return model.map(m -> new Stored(r.count(), m)).orElse(new Stored(0, null));
    }

    /** Chunks 0..n-1 that exist and carry a vector of {@code model}. */
    public int completeUpTo(UUID versionId, int n, String model) {
        return jdbc.sql("""
                SELECT count(*) FROM document_chunks c
                WHERE c.document_version_id = :v AND c.ordinal >= 0 AND c.ordinal < :n
                  AND EXISTS (SELECT 1 FROM chunk_embeddings e WHERE e.chunk_id = c.id AND e.embedding_model = :m)
                """).param("v", versionId).param("n", n).param("m", model).query(Integer.class).single();
    }

    /** Removes chunks an earlier attempt wrote beyond the final count (never active, never cited). */
    public int deleteFrom(UUID versionId, int ordinal) {
        return jdbc.sql("DELETE FROM document_chunks WHERE document_version_id = :v AND ordinal >= :o AND NOT active")
                .param("v", versionId).param("o", ordinal).update();
    }

    /** One version's chunks become active, every other version's of the document inactive (Ch.22.4). */
    public void activateOnly(UUID projectId, UUID documentId, UUID versionId) {
        jdbc.sql("""
                UPDATE document_chunks c SET active = (c.document_version_id = :v)
                FROM document_versions v
                WHERE c.project_id = :p AND v.id = c.document_version_id AND v.project_id = :p AND v.document_id = :d
                  AND c.active IS DISTINCT FROM (c.document_version_id = :v)
                """).param("p", projectId).param("d", documentId).param("v", versionId).update();
    }

    static String vector(List<Double> values) {
        return values.stream().map(d -> Double.toString(d)).collect(Collectors.joining(",", "[", "]"));
    }
}
