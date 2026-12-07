-- Blueprint Ch.15.9 hybrid search (lexical + vector, reciprocal rank fusion), with named parameters.
-- :project uuid, :query text, :embedding '[..]' text, :model text, :limit int
WITH lexical AS (
  SELECT c.id, row_number() OVER (ORDER BY ts_rank_cd(c.tsv, q) DESC, c.id) AS r
  FROM document_chunks c, websearch_to_tsquery('english', :query) q
  WHERE c.project_id = :project AND c.active AND c.tsv @@ q
  ORDER BY r LIMIT 50
), semantic AS (
  SELECT id, row_number() OVER (ORDER BY dist, id) AS r FROM (
    SELECT c.id, e.embedding <=> cast(:embedding AS vector) AS dist
    FROM chunk_embeddings e
    JOIN document_chunks c ON c.project_id = e.project_id AND c.id = e.chunk_id
    WHERE e.project_id = :project AND e.embedding_model = :model AND c.active
    ORDER BY e.embedding <=> cast(:embedding AS vector) LIMIT 50
  ) s
), fused AS (
  SELECT id, sum(1.0 / (60 + r)) AS rrf
  FROM (SELECT * FROM lexical UNION ALL SELECT * FROM semantic) u
  GROUP BY id
)
SELECT c.id AS chunk_id, d.id AS document_id, v.version_no, c.section_path,
       c.page_start, c.page_end, c.content, f.rrf
FROM fused f
JOIN document_chunks c    ON c.id = f.id AND c.project_id = :project
JOIN document_versions v  ON v.id = c.document_version_id AND v.project_id = :project
JOIN documents d          ON d.id = v.document_id AND d.project_id = :project AND d.deleted_at IS NULL
ORDER BY f.rrf DESC, c.id
LIMIT :limit
