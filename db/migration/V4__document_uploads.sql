-- U09: pending uploads (blueprint Ch.15.3 steps 1-3, Ch.20.10).
--
-- The blueprint creates document_versions only after the Core has verified the uploaded object (step 3), but the
-- registration already fixes the object key, size, type and SHA-256 that the presigned URL is limited to. They are
-- kept here until completion; document_versions keeps its NOT NULL columns for verified files only (deviation D31).
-- A row is removed when its upload expires unused, when a newer upload of the same document is registered, or with
-- its document.

CREATE TABLE document_uploads (
  id           uuid PRIMARY KEY DEFAULT gen_random_uuid(),
  project_id   uuid NOT NULL,
  document_id  uuid NOT NULL,
  version_no   integer NOT NULL CHECK (version_no > 0),
  object_key   text NOT NULL UNIQUE,
  filename     text NOT NULL,
  sha256       char(64) NOT NULL,
  size_bytes   bigint NOT NULL CHECK (size_bytes > 0),
  mime_type    text NOT NULL,
  requested_by uuid NOT NULL REFERENCES users(id),
  expires_at   timestamptz NOT NULL,
  completed_at timestamptz,
  created_at   timestamptz NOT NULL DEFAULT now(),
  UNIQUE (document_id, version_no),
  FOREIGN KEY (project_id, document_id) REFERENCES documents(project_id, id) ON DELETE CASCADE
);
CREATE INDEX ix_upload_pending ON document_uploads(expires_at) WHERE completed_at IS NULL;
CREATE INDEX ix_upload_hash ON document_uploads(project_id, sha256) WHERE completed_at IS NULL;

-- Purge pass for deleted documents (Ch.17.8) and the "latest job" lookup for the status endpoint.
CREATE INDEX ix_doc_deleting ON documents(deleted_at) WHERE status = 'DELETING';
CREATE INDEX ix_ingest_version ON ingestion_jobs(document_version_id, created_at DESC);
-- Each module's relay reads only its own stream (rw:agent-commands, rw:ingestion-commands).
CREATE INDEX ix_outbox_stream_pending ON outbox_events(stream, id) WHERE published_at IS NULL;
