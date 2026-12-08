package ai.researchworkspace.knowledge.repository;

import ai.researchworkspace.common.domain.Cursor;
import ai.researchworkspace.knowledge.domain.CitableSource;
import ai.researchworkspace.knowledge.domain.Source;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.json.JsonMapper;

/** Data layer for {@code project_sources} (blueprint Ch.17, Ch.20.11 sources). */
@Repository
public class SourceRepository {
    private static final TypeReference<Map<String, Object>> MAP = new TypeReference<>() {};
    private static final String COLUMNS = """
            id, source_type, title, authors, publication_year, venue, doi, url, verification_status, inclusion,
            duplicate_of_id, metadata, created_at""";

    private final JdbcClient jdbc;
    private final JsonMapper json;

    public SourceRepository(JdbcClient jdbc, JsonMapper json) {
        this.jdbc = jdbc;
        this.json = json;
    }

    /** Newest first; {@code size + 1} rows so the caller can tell whether more exist. Null filters mean "any". */
    public List<Source> list(UUID projectId, String inclusion, String verificationStatus, Cursor after, int size) {
        String sql = "SELECT " + COLUMNS + " FROM project_sources WHERE project_id = :p"
                + (inclusion == null ? "" : " AND inclusion = :inc")
                + (verificationStatus == null ? "" : " AND verification_status = :vs")
                + (after == null ? "" : " AND (created_at, id) < (:at, :id)")
                + " ORDER BY created_at DESC, id DESC LIMIT :n";
        var spec = jdbc.sql(sql).param("p", projectId).param("n", size + 1);
        if (inclusion != null) {
            spec = spec.param("inc", inclusion);
        }
        if (verificationStatus != null) {
            spec = spec.param("vs", verificationStatus);
        }
        if (after != null) {
            spec = spec.param("at", after.at().atOffset(ZoneOffset.UTC)).param("id", after.id());
        }
        return spec.query(this::source).list();
    }

    /**
     * Sources agents may cite: not EXCLUDED, not a duplicate; INCLUDED first, then newest. Each with the newest live
     * document linked to it ({@code documents.source_id}), if any.
     */
    public List<CitableSource> citable(UUID projectId, int limit) {
        return jdbc.sql("""
                SELECT s.id, s.source_type, s.title, s.authors, s.publication_year, s.venue, s.doi, s.url,
                       s.verification_status, s.inclusion,
                       (SELECT d.id FROM documents d WHERE d.project_id = s.project_id AND d.source_id = s.id
                          AND d.deleted_at IS NULL ORDER BY d.created_at DESC LIMIT 1) AS document_id
                FROM project_sources s
                WHERE s.project_id = :p AND s.inclusion <> 'EXCLUDED' AND s.duplicate_of_id IS NULL
                ORDER BY (s.inclusion = 'INCLUDED') DESC, s.created_at DESC, s.id DESC
                LIMIT :n
                """).param("p", projectId).param("n", limit)
                .query((rs, i) -> new CitableSource(rs.getObject("id", UUID.class), rs.getString("source_type"),
                        rs.getString("title"), FindingRepository.authors(json, rs.getString("authors")),
                        (Integer) rs.getObject("publication_year"), rs.getString("venue"), rs.getString("doi"),
                        rs.getString("url"), rs.getString("verification_status"), rs.getString("inclusion"),
                        rs.getObject("document_id", UUID.class)))
                .list();
    }

    /** The ids among {@code ids} that are sources of the project. */
    public java.util.Set<UUID> existing(UUID projectId, java.util.Collection<UUID> ids) {
        if (ids.isEmpty()) {
            return java.util.Set.of();
        }
        return new java.util.HashSet<>(jdbc.sql("SELECT id FROM project_sources WHERE project_id = :p AND id IN (:ids)")
                .param("p", projectId).param("ids", ids).query(UUID.class).list());
    }

    public Optional<Source> find(UUID projectId, UUID sourceId) {
        return jdbc.sql("SELECT " + COLUMNS + " FROM project_sources WHERE project_id = :p AND id = :s")
                .param("p", projectId).param("s", sourceId).query(this::source).optional();
    }

    public boolean setInclusion(UUID projectId, UUID sourceId, String inclusion) {
        return jdbc.sql("UPDATE project_sources SET inclusion = :i WHERE project_id = :p AND id = :s")
                .param("p", projectId).param("s", sourceId).param("i", inclusion).update() == 1;
    }

    /** Confirms an open merge proposal: the duplicate stays linked and is excluded from what agents read. */
    public boolean confirmMerge(UUID projectId, UUID sourceId) {
        return jdbc.sql("""
                UPDATE project_sources SET metadata = metadata || jsonb_build_object('merge', :m), inclusion = 'EXCLUDED'
                WHERE project_id = :p AND id = :s AND duplicate_of_id IS NOT NULL
                  AND coalesce(metadata->>'merge', '') <> :m
                """).param("p", projectId).param("s", sourceId).param("m", Source.MERGE_CONFIRMED).update() == 1;
    }

    /** Dismisses an open merge proposal: the source stands on its own. */
    public boolean dismissMerge(UUID projectId, UUID sourceId) {
        return jdbc.sql("""
                UPDATE project_sources SET duplicate_of_id = NULL, metadata = metadata - 'merge'
                WHERE project_id = :p AND id = :s AND duplicate_of_id IS NOT NULL
                  AND coalesce(metadata->>'merge', '') <> :m
                """).param("p", projectId).param("s", sourceId).param("m", Source.MERGE_CONFIRMED).update() == 1;
    }

    private Source source(ResultSet rs, int i) throws SQLException {
        return new Source(rs.getObject("id", UUID.class), rs.getString("source_type"), rs.getString("title"),
                FindingRepository.authors(json, rs.getString("authors")), (Integer) rs.getObject("publication_year"),
                rs.getString("venue"), rs.getString("doi"), rs.getString("url"), rs.getString("verification_status"),
                rs.getString("inclusion"), rs.getObject("duplicate_of_id", UUID.class),
                json.readValue(rs.getString("metadata"), MAP), FindingRepository.instant(rs, "created_at"));
    }
}
