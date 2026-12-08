package ai.researchworkspace.knowledge.repository;

import ai.researchworkspace.common.domain.Cursor;
import ai.researchworkspace.knowledge.domain.ContextFinding;
import ai.researchworkspace.knowledge.domain.Evidence;
import ai.researchworkspace.knowledge.domain.Finding;
import ai.researchworkspace.knowledge.domain.SearchHit;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.json.JsonMapper;

/** Data layer for {@code research_findings} and {@code finding_evidence} (blueprint Ch.15.5-15.6, Ch.24). */
@Repository
public class FindingRepository {
    private static final TypeReference<Map<String, Object>> MAP = new TypeReference<>() {};
    private static final TypeReference<List<Object>> LIST = new TypeReference<>() {};
    private static final String COLUMNS = """
            id, project_id, execution_id, created_by_user_id, finding_type, category, statement, attributes,
            review_status, stale, reviewed_by, reviewed_at, review_note, supersedes_id, version, created_at""";

    /** List filters; null means "any". */
    public record Filter(String reviewStatus, String findingType, Boolean stale, UUID executionId) {}

    /** A row to write; {@code reviewedBy} is set for findings created already reviewed (an edit of an approved one). */
    public record NewFinding(UUID projectId, UUID executionId, UUID createdBy, String findingType, String category,
                             String statement, Map<String, Object> attributes, String reviewStatus, UUID reviewedBy,
                             String reviewNote, UUID supersedesId) {}

    public record NewEvidence(UUID chunkId, UUID sourceId, String relation, String quote, String quoteSha256,
                              Integer pageNumber, String section, boolean quoteLocated, String supportVerdict,
                              Map<String, Object> verifier) {}

    private final JdbcClient jdbc;
    private final JsonMapper json;

    public FindingRepository(JdbcClient jdbc, JsonMapper json) {
        this.jdbc = jdbc;
        this.json = json;
    }

    // ---- writes -------------------------------------------------------------------------------------------------

    public UUID insert(NewFinding f) {
        return jdbc.sql("""
                INSERT INTO research_findings (project_id, execution_id, created_by_user_id, finding_type, category,
                                               statement, attributes, review_status, reviewed_by, reviewed_at,
                                               review_note, supersedes_id)
                VALUES (:p, :e, :u, :t, :c, :s, cast(:a AS jsonb), :rs, :rb,
                        CASE WHEN cast(:rb AS uuid) IS NULL THEN NULL ELSE now() END, :note, :sup)
                RETURNING id
                """).param("p", f.projectId()).param("e", f.executionId()).param("u", f.createdBy())
                .param("t", f.findingType()).param("c", f.category()).param("s", f.statement())
                .param("a", json.writeValueAsString(f.attributes() == null ? Map.of() : f.attributes()))
                .param("rs", f.reviewStatus()).param("rb", f.reviewedBy()).param("note", f.reviewNote())
                .param("sup", f.supersedesId())
                .query(UUID.class).single();
    }

    public void insertEvidence(UUID projectId, UUID findingId, NewEvidence e) {
        jdbc.sql("""
                INSERT INTO finding_evidence (project_id, finding_id, chunk_id, source_id, relation, quote, quote_sha256,
                                              page_number, section, quote_located, support_verdict, verifier)
                VALUES (:p, :f, :c, :s, :r, :q, :h, :page, :sec, :loc, :v, cast(:vf AS jsonb))
                """).param("p", projectId).param("f", findingId).param("c", e.chunkId()).param("s", e.sourceId())
                .param("r", e.relation()).param("q", e.quote()).param("h", e.quoteSha256())
                .param("page", e.pageNumber()).param("sec", e.section()).param("loc", e.quoteLocated())
                .param("v", e.supportVerdict())
                .param("vf", json.writeValueAsString(e.verifier() == null ? Map.of() : e.verifier()))
                .update();
    }

    /** Copies a finding's evidence rows to another finding (an edit keeps what the statement rests on). */
    public int copyEvidence(UUID projectId, UUID fromFinding, UUID toFinding) {
        return jdbc.sql("""
                INSERT INTO finding_evidence (project_id, finding_id, chunk_id, source_id, relation, quote, quote_sha256,
                                              page_number, section, quote_located, support_verdict, verifier)
                SELECT project_id, :to, chunk_id, source_id, relation, quote, quote_sha256, page_number, section,
                       quote_located, support_verdict, verifier
                FROM finding_evidence WHERE project_id = :p AND finding_id = :from ORDER BY created_at, id
                """).param("p", projectId).param("from", fromFinding).param("to", toFinding).update();
    }

    /**
     * Moves a finding to a review status if its version is still {@code expectedVersion}; bumps the version. A review
     * (APPROVED/REJECTED) records who and when; approving also clears the stale flag (the user re-reviewed it).
     * Returns false when the version did not match.
     */
    public boolean review(UUID projectId, UUID findingId, long expectedVersion, String status, UUID userId,
                          String note, Map<String, Object> addAttributes) {
        return jdbc.sql("""
                UPDATE research_findings SET review_status = :s, reviewed_by = :u, reviewed_at = now(),
                       review_note = :note, version = version + 1, attributes = attributes || cast(:a AS jsonb),
                       stale = CASE WHEN :s = 'APPROVED' THEN false ELSE stale END
                WHERE project_id = :p AND id = :f AND version = :v
                """).param("p", projectId).param("f", findingId).param("v", expectedVersion).param("s", status)
                .param("u", userId).param("note", note)
                .param("a", json.writeValueAsString(addAttributes == null ? Map.of() : addAttributes))
                .update() == 1;
    }

    /** SUPERSEDED keeps the earlier review (who approved it and when) for audit. */
    public boolean supersede(UUID projectId, UUID findingId, long expectedVersion) {
        return jdbc.sql("""
                UPDATE research_findings SET review_status = 'SUPERSEDED', version = version + 1
                WHERE project_id = :p AND id = :f AND version = :v
                """).param("p", projectId).param("f", findingId).param("v", expectedVersion).update() == 1;
    }

    // ---- reads --------------------------------------------------------------------------------------------------

    public Optional<Finding> find(UUID projectId, UUID findingId) {
        return jdbc.sql("SELECT " + COLUMNS + " FROM research_findings WHERE project_id = :p AND id = :f")
                .param("p", projectId).param("f", findingId).query(this::finding).optional();
    }

    public Optional<Finding> lock(UUID projectId, UUID findingId) {
        return jdbc.sql("SELECT " + COLUMNS + " FROM research_findings WHERE project_id = :p AND id = :f FOR UPDATE")
                .param("p", projectId).param("f", findingId).query(this::finding).optional();
    }

    public List<Finding> findAll(UUID projectId, Collection<UUID> ids) {
        if (ids.isEmpty()) {
            return List.of();
        }
        return jdbc.sql("SELECT " + COLUMNS + " FROM research_findings WHERE project_id = :p AND id = ANY(:ids)")
                .param("p", projectId).param("ids", ids.toArray(UUID[]::new)).query(this::finding).list();
    }

    /** Newest first, keyset by (created_at, id); fetches {@code size + 1} rows so the caller can tell if more exist. */
    public List<Finding> list(UUID projectId, Filter f, Cursor cursor, int size) {
        StringBuilder sql = new StringBuilder("SELECT " + COLUMNS + " FROM research_findings WHERE project_id = :p");
        Map<String, Object> params = new LinkedHashMap<>();
        params.put("p", projectId);
        if (f.reviewStatus() != null) {
            sql.append(" AND review_status = :rs");
            params.put("rs", f.reviewStatus());
        }
        if (f.findingType() != null) {
            sql.append(" AND finding_type = :t");
            params.put("t", f.findingType());
        }
        if (f.stale() != null) {
            sql.append(" AND stale = :st");
            params.put("st", f.stale());
        }
        if (f.executionId() != null) {
            sql.append(" AND execution_id = :e");
            params.put("e", f.executionId());
        }
        if (cursor != null) {
            sql.append(" AND (created_at, id) < (:at, :id)");
            params.put("at", OffsetDateTime.ofInstant(cursor.at(), java.time.ZoneOffset.UTC));
            params.put("id", cursor.id());
        }
        sql.append(" ORDER BY created_at DESC, id DESC LIMIT :n");
        params.put("n", size + 1);
        return jdbc.sql(sql.toString()).params(params).query(this::finding).list();
    }

    /**
     * Evidence of a finding with its provenance (Ch.24.1): the document and version through the chunk, the
     * bibliographic record through the evidence's source or the document's source.
     */
    public List<Evidence> evidence(UUID projectId, UUID findingId) {
        return jdbc.sql("""
                SELECT e.id, e.chunk_id, e.source_id, e.relation, e.quote, e.quote_sha256, e.page_number, e.section,
                       e.quote_located, e.support_verdict, e.verifier,
                       d.id AS document_id, v.version_no, (c.active AND d.current_version_id = v.id) AS current,
                       coalesce(s.title, d.filename) AS title, s.authors, s.publication_year, s.doi, s.url, s.verification_status
                FROM finding_evidence e
                LEFT JOIN document_chunks c ON c.id = e.chunk_id AND c.project_id = :p
                LEFT JOIN document_versions v ON v.id = c.document_version_id AND v.project_id = :p
                LEFT JOIN documents d ON d.id = v.document_id AND d.project_id = :p AND d.deleted_at IS NULL
                LEFT JOIN project_sources s ON s.project_id = :p AND s.id = coalesce(e.source_id, d.source_id)
                WHERE e.project_id = :p AND e.finding_id = :f
                ORDER BY e.created_at, e.id
                """).param("p", projectId).param("f", findingId).query((rs, i) -> new Evidence(
                rs.getObject("id", UUID.class), rs.getObject("chunk_id", UUID.class),
                rs.getObject("source_id", UUID.class), rs.getString("relation"), rs.getString("quote"),
                rs.getString("quote_sha256"), (Integer) rs.getObject("page_number"), rs.getString("section"),
                rs.getBoolean("quote_located"), rs.getString("support_verdict"),
                json.readValue(rs.getString("verifier"), MAP), rs.getObject("document_id", UUID.class),
                (Integer) rs.getObject("version_no"), rs.getBoolean("current"), rs.getString("title"),
                authors(json, rs.getString("authors")),
                (Integer) rs.getObject("publication_year"), rs.getString("doi"), rs.getString("url"),
                rs.getString("verification_status"))).list();
    }

    /** Verdicts of each finding's evidence, for the bulk-approval rule (Ch.15.6). */
    public Map<UUID, List<String>> verdicts(UUID projectId, Collection<UUID> findingIds) {
        Map<UUID, List<String>> out = new LinkedHashMap<>();
        if (findingIds.isEmpty()) {
            return out;
        }
        jdbc.sql("""
                SELECT finding_id, support_verdict FROM finding_evidence
                WHERE project_id = :p AND finding_id = ANY(:ids)
                """).param("p", projectId).param("ids", findingIds.toArray(UUID[]::new))
                .query((rs, i) -> Map.entry(rs.getObject(1, UUID.class), rs.getString(2))).list()
                .forEach(e -> out.computeIfAbsent(e.getKey(), k -> new ArrayList<>()).add(e.getValue()));
        return out;
    }

    /**
     * APPROVED findings for an agent's context (Ch.8.2, Ch.15.2): SUPPORTED first, then newest, with up to two
     * evidence quotes each. REJECTED, PROPOSED and SUPERSEDED findings are never returned.
     */
    public List<ContextFinding> approvedForContext(UUID projectId, int limit) {
        Map<UUID, List<ContextFinding.Quote>> quotes = new LinkedHashMap<>();
        List<ContextFinding> rows = jdbc.sql("""
                SELECT id, finding_type, category, statement, stale,
                       coalesce((attributes ->> 'unverifiedAcknowledged')::boolean, false) AS ack
                FROM research_findings
                WHERE project_id = :p AND review_status = 'APPROVED'
                ORDER BY (finding_type = 'SUPPORTED') DESC, created_at DESC, id DESC
                LIMIT :n
                """).param("p", projectId).param("n", limit).query((rs, i) -> new ContextFinding(
                rs.getObject("id", UUID.class), rs.getString("finding_type"), rs.getString("category"),
                rs.getString("statement"), rs.getBoolean("stale"), rs.getBoolean("ack"), List.of())).list();
        if (rows.isEmpty()) {
            return rows;
        }
        jdbc.sql("""
                SELECT finding_id, document_id, page_number, quote FROM (
                  SELECT e.finding_id, v.document_id, e.page_number, e.quote,
                         row_number() OVER (PARTITION BY e.finding_id ORDER BY e.created_at, e.id) AS n
                  FROM finding_evidence e
                  LEFT JOIN document_chunks c ON c.id = e.chunk_id AND c.project_id = :p
                  LEFT JOIN document_versions v ON v.id = c.document_version_id AND v.project_id = :p
                  WHERE e.project_id = :p AND e.finding_id = ANY(:ids)) x
                WHERE n <= 2
                """).param("p", projectId)
                .param("ids", rows.stream().map(ContextFinding::findingId).toArray(UUID[]::new))
                .query((rs, i) -> {
                    quotes.computeIfAbsent(rs.getObject("finding_id", UUID.class), k -> new ArrayList<>())
                            .add(new ContextFinding.Quote(rs.getObject("document_id", UUID.class),
                                    (Integer) rs.getObject("page_number"), rs.getString("quote")));
                    return 0;
                }).list();
        return rows.stream().map(f -> new ContextFinding(f.findingId(), f.findingType(), f.category(), f.statement(),
                f.stale(), f.unverifiedAcknowledged(), quotes.getOrDefault(f.findingId(), List.of()))).toList();
    }

    /** Full-text search over findings a user may see in search: not REJECTED, not SUPERSEDED (Ch.15.6). */
    public List<SearchHit> search(UUID projectId, String tsquery, int limit) {
        return jdbc.sql("""
                SELECT f.id, f.category, f.statement, f.finding_type, f.review_status, f.stale,
                       ts_rank_cd(f.tsv, q) AS rank,
                       ts_headline('english', f.statement, q,
                                   'MaxWords=40, MinWords=15, StartSel="", StopSel="", MaxFragments=1') AS snippet
                FROM research_findings f, cast(:q AS tsquery) q
                WHERE f.project_id = :p AND f.review_status IN ('PROPOSED','APPROVED') AND f.tsv @@ q
                ORDER BY rank DESC, f.id
                LIMIT :n
                """).param("p", projectId).param("q", tsquery).param("n", limit).query((rs, i) -> new SearchHit(
                SearchHit.FINDING, rs.getObject("id", UUID.class), rs.getString("category"),
                rs.getString("snippet"), rs.getDouble("rank"), null, null, null, null,
                rs.getString("finding_type"), rs.getString("review_status"), rs.getBoolean("stale"))).list();
    }

    private Finding finding(ResultSet rs, int i) throws SQLException {
        return new Finding(rs.getObject("id", UUID.class), rs.getObject("project_id", UUID.class),
                rs.getObject("execution_id", UUID.class), rs.getObject("created_by_user_id", UUID.class),
                rs.getString("finding_type"), rs.getString("category"), rs.getString("statement"),
                json.readValue(rs.getString("attributes"), MAP), rs.getString("review_status"),
                rs.getBoolean("stale"), rs.getObject("reviewed_by", UUID.class), instant(rs, "reviewed_at"),
                rs.getString("review_note"), rs.getObject("supersedes_id", UUID.class), rs.getLong("version"),
                instant(rs, "created_at"));
    }

    /** Author names from {@code authors} jsonb: plain strings, or objects with a {@code name}/{@code display_name}. */
    static List<String> authors(JsonMapper json, String raw) {
        if (raw == null) {
            return List.of();
        }
        List<String> out = new ArrayList<>();
        for (Object a : json.readValue(raw, LIST)) {
            if (a instanceof Map<?, ?> m) {
                Object name = m.get("name") != null ? m.get("name") : m.get("display_name");
                if (name != null) {
                    out.add(name.toString());
                }
            } else if (a != null) {
                out.add(a.toString());
            }
        }
        return out;
    }

    static Instant instant(ResultSet rs, String column) throws SQLException {
        OffsetDateTime t = rs.getObject(column, OffsetDateTime.class);
        return t == null ? null : t.toInstant();
    }
}
