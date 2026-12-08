-- U19: tabular data files (CSV) for statistical analysis (FR-18; Ch.31.9 "tabular data tables for CSV are the one
-- planned feature migration"; D86).
--
-- A data file is uploaded like a document (register, PUT to a presigned URL, complete), then read and profiled by
-- the Core at completion: rows, and per column its inferred type, missing and distinct counts. The bytes stay in
-- object storage; agents read them only through the execution-scoped internal route.

CREATE TABLE data_files (
  id             uuid PRIMARY KEY DEFAULT gen_random_uuid(),
  project_id     uuid NOT NULL REFERENCES projects(id) ON DELETE CASCADE,
  uploaded_by    uuid NOT NULL REFERENCES users(id),
  filename       text NOT NULL CHECK (length(filename) BETWEEN 1 AND 255),
  object_key     text NOT NULL UNIQUE,
  size_bytes     bigint NOT NULL CHECK (size_bytes > 0),
  sha256         char(64) NOT NULL,
  status         text NOT NULL CHECK (status IN ('PENDING', 'READY', 'FAILED')),
  row_count      integer CHECK (row_count >= 0),
  delimiter      text CHECK (delimiter IN (',', ';', E'\t')),
  columns        jsonb NOT NULL DEFAULT '[]'::jsonb,
  failure_reason text,
  expires_at     timestamptz NOT NULL,
  created_at     timestamptz NOT NULL DEFAULT now(),
  completed_at   timestamptz
);
CREATE INDEX ix_data_files_project ON data_files(project_id, created_at DESC);
-- The same content once per project (failed attempts do not count).
CREATE UNIQUE INDEX ux_data_files_hash ON data_files(project_id, sha256) WHERE status <> 'FAILED';
CREATE INDEX ix_data_files_pending ON data_files(expires_at) WHERE status = 'PENDING';
