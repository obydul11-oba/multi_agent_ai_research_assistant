-- U11: Knowledge Hub (blueprint Ch.15, Ch.20.11, Ch.24).

-- FR-10 "search project knowledge across documents, findings and notes": notes get the same generated full-text
-- column that chunks and findings already have.
ALTER TABLE project_notes
  ADD COLUMN tsv tsvector GENERATED ALWAYS AS (to_tsvector('english', title || ' ' || body)) STORED;
CREATE INDEX ix_note_tsv ON project_notes USING gin (tsv);

-- Keyset lists (newest first) for findings and sources; findings of one execution.
CREATE INDEX ix_find_list ON research_findings(project_id, created_at DESC, id DESC);
CREATE INDEX ix_find_exec ON research_findings(project_id, execution_id) WHERE execution_id IS NOT NULL;
CREATE INDEX ix_source_list ON project_sources(project_id, created_at DESC, id DESC);

-- Approved outputs offered to agents as context (Ch.15.2).
CREATE INDEX ix_output_reuse ON execution_outputs(project_id, created_at DESC) WHERE reuse_status = 'APPROVED';
