package ai.researchworkspace.knowledge.repository;

import ai.researchworkspace.knowledge.domain.ChunkFacts;
import ai.researchworkspace.knowledge.domain.DocumentAvailability;
import ai.researchworkspace.knowledge.domain.Passage;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/** Data layer for passages and the document links of the Knowledge Hub (findings: FindingRepository). */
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

    /**
     * The OR-query of a text's lexemes ({@code 'rice' | 'blast'}), or null when the text has none (only stop words).
     * Any-term matching lets a natural-language question still find passages (deviation D24).
     */
    public String orQuery(String text) {
        return jdbc.sql("""
                SELECT string_agg(quote_literal(l), ' | ')
                FROM unnest(tsvector_to_array(to_tsvector('english', :t))) l
                """).param("t", text).query(String.class).optional().orElse(null);
    }

    /**
     * Hybrid search over the active chunks of usable, current document versions in one project (blueprint Ch.15.9):
     * lexical ranking, plus vector ranking when a query embedding is given, fused by reciprocal rank. Reference-list
     * chunks are excluded unless {@code chunkTypes} asks for them (Ch.22.3).
     *
     * @param documentIds restrict to these documents, or null for the whole project
     * @param chunkTypes  restrict to these chunk types, or null for every type except REFERENCE
     * @param embedding   pgvector literal such as {@code [0.1,...]}, or null for lexical only
     */
    public List<Passage> search(UUID projectId, Collection<UUID> documentIds, Collection<String> chunkTypes,
                                String query, String embedding, String embeddingModel, int limit) {
        String docFilter = documentIds == null ? "" : " AND d.id = ANY(:docs)";
        String typeFilter = chunkTypes == null ? " AND c.chunk_type <> 'REFERENCE'" : " AND c.chunk_type = ANY(:types)";
        String semantic = embedding == null ? "SELECT NULL::uuid AS id, NULL::bigint AS r WHERE false" : """
                SELECT id, row_number() OVER (ORDER BY dist, id) AS r FROM (
                  SELECT c.id, e.embedding <=> cast(:embedding AS vector) AS dist
                  FROM chunk_embeddings e
                  JOIN scope c ON c.id = e.chunk_id
                  WHERE e.project_id = :p AND e.embedding_model = :model
                  ORDER BY e.embedding <=> cast(:embedding AS vector) LIMIT 50
                ) s""";
        String sql = """
                WITH scope AS (
                  SELECT c.id, c.tsv, c.content, c.page_start, c.page_end, c.section_path, c.chunk_type,
                         d.id AS document_id, d.filename, v.version_no
                  FROM document_chunks c
                  JOIN document_versions v ON v.id = c.document_version_id AND v.project_id = :p
                  JOIN documents d ON d.id = v.document_id AND d.project_id = :p AND d.current_version_id = v.id
                  WHERE c.project_id = :p AND c.active AND d.deleted_at IS NULL AND d.status IN ('READY','PARTIAL')
                  %s%s
                ), terms AS (
                  SELECT (SELECT string_agg(quote_literal(l), ' | ')
                          FROM unnest(tsvector_to_array(to_tsvector('english', :query))) l) AS t
                ), q AS (
                  SELECT CASE WHEN t IS NULL THEN NULL ELSE t::tsquery END AS q FROM terms
                ), lexical AS (
                  SELECT s.id, row_number() OVER (ORDER BY ts_rank_cd(s.tsv, q.q) DESC, s.id) AS r
                  FROM scope s, q WHERE q.q IS NOT NULL AND s.tsv @@ q.q
                  ORDER BY r LIMIT 50
                ), semantic AS (
                  %s
                ), fused AS (
                  SELECT id, sum(1.0 / (60 + r)) AS rrf
                  FROM (SELECT * FROM lexical UNION ALL SELECT * FROM semantic) u GROUP BY id
                )
                SELECT s.id, s.document_id, s.version_no, s.filename, s.page_start, s.page_end, s.section_path,
                       s.chunk_type, s.content, f.rrf,
                       CASE WHEN q.q IS NULL THEN left(s.content, 300)
                            ELSE ts_headline('english', s.content, q.q,
                                    'MaxWords=40, MinWords=15, StartSel="", StopSel="", MaxFragments=1') END AS snippet
                FROM fused f JOIN scope s ON s.id = f.id, q
                ORDER BY f.rrf DESC, s.id
                LIMIT :limit
                """.formatted(docFilter, typeFilter, semantic);
        var spec = jdbc.sql(sql).param("p", projectId).param("query", query).param("limit", limit);
        if (documentIds != null) {
            spec = spec.param("docs", documentIds.toArray(UUID[]::new));
        }
        if (chunkTypes != null) {
            spec = spec.param("types", chunkTypes.toArray(String[]::new));
        }
        if (embedding != null) {
            spec = spec.param("embedding", embedding).param("model", embeddingModel);
        }
        return spec.query((rs, i) -> new Passage(rs.getObject("id", UUID.class),
                rs.getObject("document_id", UUID.class), rs.getInt("version_no"), rs.getString("filename"),
                rs.getInt("page_start"), rs.getInt("page_end"), rs.getString("section_path"),
                rs.getString("chunk_type"), rs.getString("content"), rs.getString("snippet"),
                rs.getDouble("rrf"))).list();
    }

    /** Documents of {@code documentIds} that retrieval cannot read: not READY/PARTIAL, deleted, or unknown. */
    public List<DocumentAvailability> unavailable(UUID projectId, Collection<UUID> documentIds) {
        if (documentIds.isEmpty()) {
            return List.of();
        }
        return jdbc.sql("""
                SELECT i.id, d.filename,
                       CASE WHEN d.id IS NULL OR d.deleted_at IS NOT NULL THEN 'NOT_FOUND' ELSE d.status END AS status
                FROM unnest(cast(:ids AS uuid[])) AS i(id)
                LEFT JOIN documents d ON d.id = i.id AND d.project_id = :p
                WHERE d.id IS NULL OR d.deleted_at IS NOT NULL OR d.status NOT IN ('READY','PARTIAL')
                   OR d.current_version_id IS NULL
                ORDER BY i.id
                """).param("p", projectId).param("ids", documentIds.toArray(UUID[]::new))
                .query((rs, i) -> new DocumentAvailability(rs.getObject("id", UUID.class), rs.getString("filename"),
                        rs.getString("status"))).list();
    }

    /** Text, page, section and the document's source of each cited chunk of this project. */
    public Map<UUID, ChunkFacts> chunkFacts(UUID projectId, Collection<UUID> chunkIds) {
        Map<UUID, ChunkFacts> out = new HashMap<>();
        if (chunkIds.isEmpty()) {
            return out;
        }
        jdbc.sql("""
                SELECT c.id, c.content, c.page_start, c.section_path, d.source_id
                FROM document_chunks c
                JOIN document_versions v ON v.id = c.document_version_id AND v.project_id = :p
                JOIN documents d ON d.id = v.document_id AND d.project_id = :p
                WHERE c.project_id = :p AND c.id = ANY(:ids)
                """).param("p", projectId).param("ids", chunkIds.toArray(UUID[]::new))
                .query((rs, i) -> new ChunkFacts(rs.getObject("id", UUID.class), rs.getString("content"),
                        rs.getInt("page_start"), rs.getString("section_path"), rs.getObject("source_id", UUID.class)))
                .list().forEach(f -> out.put(f.chunkId(), f));
        return out;
    }

    /** A PAPER source for an uploaded file (Ch.17.8: every uploaded paper has one, so evidence can outlive it). */
    public UUID insertUploadedPaper(UUID projectId, String title, String fingerprint) {
        return jdbc.sql("""
                INSERT INTO project_sources (project_id, source_type, title, title_fingerprint, inclusion, metadata)
                VALUES (:p, 'PAPER', :t, :fp, 'INCLUDED', '{"origin":"UPLOAD"}')
                RETURNING id
                """).param("p", projectId).param("t", title).param("fp", fingerprint).query(UUID.class).single();
    }

    /** Distinct findings with evidence on any chunk of any version of the document. */
    public int countFindingsCitingDocument(UUID projectId, UUID documentId) {
        return jdbc.sql("""
                SELECT count(DISTINCT e.finding_id) FROM finding_evidence e
                JOIN document_chunks c ON c.id = e.chunk_id AND c.project_id = :p
                JOIN document_versions v ON v.id = c.document_version_id AND v.project_id = :p
                WHERE e.project_id = :p AND v.document_id = :d
                """).param("p", projectId).param("d", documentId).query(Integer.class).single();
    }

    /** Marks every finding that cites the document stale (Ch.17.8 step 1 of removing a document). */
    public int markFindingsCitingDocumentStale(UUID projectId, UUID documentId) {
        return jdbc.sql("""
                UPDATE research_findings f SET stale = true
                WHERE f.project_id = :p AND NOT f.stale AND f.id IN (
                  SELECT e.finding_id FROM finding_evidence e
                  JOIN document_chunks c ON c.id = e.chunk_id AND c.project_id = :p
                  JOIN document_versions v ON v.id = c.document_version_id AND v.project_id = :p
                  WHERE e.project_id = :p AND v.document_id = :d)
                """).param("p", projectId).param("d", documentId).update();
    }

    /**
     * Keeps the evidence as quoted text pointing at the document's source and drops the chunk link (Ch.17.8 step 2),
     * so the chunks can be deleted. Returns the rows changed.
     */
    public int detachEvidenceFromDocument(UUID projectId, UUID documentId, UUID sourceId) {
        return jdbc.sql("""
                UPDATE finding_evidence e SET chunk_id = NULL, source_id = coalesce(e.source_id, :s)
                FROM document_chunks c, document_versions v
                WHERE e.project_id = :p AND c.id = e.chunk_id AND c.project_id = :p
                  AND v.id = c.document_version_id AND v.project_id = :p AND v.document_id = :d
                """).param("p", projectId).param("d", documentId).param("s", sourceId).update();
    }

    /** Findings citing chunks of the document's other versions become stale when a new version is current (Ch.22.4). */
    public int markFindingsCitingOtherVersionsStale(UUID projectId, UUID documentId, UUID currentVersionId) {
        return jdbc.sql("""
                UPDATE research_findings f SET stale = true
                WHERE f.project_id = :p AND NOT f.stale AND f.id IN (
                  SELECT e.finding_id FROM finding_evidence e
                  JOIN document_chunks c ON c.id = e.chunk_id AND c.project_id = :p
                  JOIN document_versions v ON v.id = c.document_version_id AND v.project_id = :p
                  WHERE e.project_id = :p AND v.document_id = :d AND v.id <> :cur)
                """).param("p", projectId).param("d", documentId).param("cur", currentVersionId).update();
    }

    /** Whether another source of the project already holds this DOI (unique per project, Ch.17.4). */
    public boolean doiTaken(UUID projectId, UUID sourceId, String doi) {
        return jdbc.sql("""
                SELECT EXISTS (SELECT 1 FROM project_sources WHERE project_id = :p AND id <> :s AND doi = :doi
                                                              AND duplicate_of_id IS NULL)
                """).param("p", projectId).param("s", sourceId).param("doi", doi).query(Boolean.class).single();
    }

    /**
     * Writes extracted bibliographic fields onto an uploaded paper's source while it is still UNVERIFIED and was
     * created from an upload; extraction never overrides a verified or user-edited source. Null fields are kept.
     */
    public int enrichUploadedPaper(UUID projectId, UUID sourceId, String title, String fingerprint, String authorsJson,
                                   Integer year, String venue, String doi, String metadataJson) {
        return jdbc.sql("""
                UPDATE project_sources SET
                  title = coalesce(:t, title), title_fingerprint = coalesce(:fp, title_fingerprint),
                  authors = coalesce(cast(:a AS jsonb), authors), publication_year = coalesce(:y, publication_year),
                  venue = coalesce(:venue, venue), doi = coalesce(cast(:doi AS citext), doi),
                  metadata = metadata || cast(:m AS jsonb)
                WHERE project_id = :p AND id = :s AND verification_status = 'UNVERIFIED'
                  AND metadata ->> 'origin' = 'UPLOAD' AND NOT coalesce((metadata ->> 'userEdited')::boolean, false)
                """).param("p", projectId).param("s", sourceId).param("t", title).param("fp", fingerprint)
                .param("a", authorsJson).param("y", year).param("venue", venue).param("doi", doi)
                .param("m", metadataJson).update();
    }

    /** A source to insert from a discovery run (Ch.12.3); JSON columns are passed as text. */
    public record NewSource(UUID projectId, String title, String fingerprint, String authorsJson, Integer year,
                            String venue, String doi, String url, String externalIdsJson, String metadataJson,
                            String verificationStatus, Instant verifiedAt, UUID executionId,
                            UUID duplicateOfId) {}

    /** An existing, non-duplicate source with a given title fingerprint (Ch.24.5 candidates for a merge). */
    public record SourceMatch(UUID id, String firstAuthor, Integer year) {}

    /** The project's source holding this DOI, ignoring merge proposals (DOIs are unique per project, Ch.17.4). */
    public Optional<UUID> sourceWithDoi(UUID projectId, String doi) {
        return jdbc.sql("""
                SELECT id FROM project_sources WHERE project_id = :p AND doi = :doi AND duplicate_of_id IS NULL
                """).param("p", projectId).param("doi", doi).query(UUID.class).optional();
    }

    public List<SourceMatch> sourcesWithFingerprint(UUID projectId, String fingerprint) {
        return jdbc.sql("""
                SELECT id, authors ->> 0 AS first_author, publication_year FROM project_sources
                WHERE project_id = :p AND title_fingerprint = :fp AND duplicate_of_id IS NULL
                ORDER BY created_at, id LIMIT 20
                """).param("p", projectId).param("fp", fingerprint)
                .query((rs, n) -> new SourceMatch(rs.getObject("id", UUID.class), rs.getString("first_author"),
                        rs.getObject("publication_year", Integer.class))).list();
    }

    public UUID insertDiscoveredSource(NewSource s) {
        return jdbc.sql("""
                INSERT INTO project_sources (project_id, source_type, title, title_fingerprint, authors,
                  publication_year, venue, doi, url, external_ids, metadata, verification_status, verified_at,
                  inclusion, discovered_by_execution_id, duplicate_of_id)
                VALUES (:p, 'PAPER', :t, :fp, cast(:a AS jsonb), :y, :venue, cast(:doi AS citext), :url,
                  cast(:ext AS jsonb), cast(:m AS jsonb), :vs, :va, 'CANDIDATE', :ex, :dup)
                RETURNING id
                """).param("p", s.projectId()).param("t", s.title()).param("fp", s.fingerprint())
                .param("a", s.authorsJson()).param("y", s.year()).param("venue", s.venue()).param("doi", s.doi())
                .param("url", s.url()).param("ext", s.externalIdsJson()).param("m", s.metadataJson())
                .param("vs", s.verificationStatus())
                .param("va", s.verifiedAt() == null ? null : Timestamp.from(s.verifiedAt()))
                .param("ex", s.executionId()).param("dup", s.duplicateOfId()).query(UUID.class).single();
    }

    /**
     * Ch.24.4 for an uploaded paper: the platform's check of the DOI printed in it. Same guard as enrichment: only an
     * UNVERIFIED upload the user has not edited, and only while the source still holds that DOI.
     */
    public int verifyUploadedPaper(UUID projectId, UUID sourceId, String doi, String status, String metadataJson) {
        return jdbc.sql("""
                UPDATE project_sources SET verification_status = :vs,
                  verified_at = CASE WHEN :vs = 'UNVERIFIED' THEN NULL ELSE now() END,
                  metadata = metadata || cast(:m AS jsonb)
                WHERE project_id = :p AND id = :s AND verification_status = 'UNVERIFIED' AND doi = cast(:doi AS citext)
                  AND metadata ->> 'origin' = 'UPLOAD' AND NOT coalesce((metadata ->> 'userEdited')::boolean, false)
                """).param("p", projectId).param("s", sourceId).param("doi", doi).param("vs", status)
                .param("m", metadataJson).update();
    }

    /**
     * Active chunks of a readable document's current version in reading order (pdf_reader, pdf_table_extractor),
     * optionally only those overlapping a page range and of some chunk types. Title: the paper's source title, else
     * the filename.
     */
    public List<Passage> documentChunks(UUID projectId, UUID documentId, Integer pageFrom, Integer pageTo,
                                        Collection<String> chunkTypes, int limit) {
        return jdbc.sql("""
                SELECT c.id, d.id AS document_id, v.version_no, coalesce(s.title, d.filename) AS title, c.page_start,
                       c.page_end, c.section_path, c.chunk_type, c.content
                FROM documents d
                JOIN document_versions v ON v.id = d.current_version_id AND v.project_id = :p
                JOIN document_chunks c ON c.document_version_id = v.id AND c.project_id = :p AND c.active
                LEFT JOIN project_sources s ON s.id = d.source_id AND s.project_id = :p
                WHERE d.project_id = :p AND d.id = :d AND d.deleted_at IS NULL AND d.status IN ('READY','PARTIAL')
                  AND (cast(:from AS int) IS NULL OR c.page_end >= cast(:from AS int))
                  AND (cast(:to AS int) IS NULL OR c.page_start <= cast(:to AS int))
                  AND c.chunk_type = ANY(:types)
                ORDER BY c.ordinal
                LIMIT :limit
                """).param("p", projectId).param("d", documentId).param("from", pageFrom).param("to", pageTo)
                .param("types", chunkTypes.toArray(String[]::new)).param("limit", limit)
                .query((rs, i) -> new Passage(rs.getObject("id", UUID.class), rs.getObject("document_id", UUID.class),
                        rs.getInt("version_no"), rs.getString("title"), rs.getInt("page_start"), rs.getInt("page_end"),
                        rs.getString("section_path"), rs.getString("chunk_type"), rs.getString("content"), null, 0))
                .list();
    }

    public Map<UUID, String> documentTitles(UUID projectId, Collection<UUID> documentIds) {
        Map<UUID, String> out = new HashMap<>();
        if (documentIds.isEmpty()) {
            return out;
        }
        jdbc.sql("""
                SELECT d.id, coalesce(s.title, d.filename) AS title FROM documents d
                LEFT JOIN project_sources s ON s.id = d.source_id AND s.project_id = :p
                WHERE d.project_id = :p AND d.id = ANY(:ids)
                """).param("p", projectId).param("ids", documentIds.toArray(UUID[]::new))
                .query((rs, i) -> out.put(rs.getObject("id", UUID.class), rs.getString("title"))).list();
        return out;
    }
}
