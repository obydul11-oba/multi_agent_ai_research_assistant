-- V1: core schema. Source: blueprint Appendix B (pp.146-151), tested there on PostgreSQL 16 + pgvector.
-- Target: PostgreSQL 18 + pgvector 0.8.x. Never edit this file once applied; add V2, V3, ...
CREATE EXTENSION IF NOT EXISTS vector;
CREATE EXTENSION IF NOT EXISTS citext;

CREATE TABLE users (
  id            uuid PRIMARY KEY DEFAULT gen_random_uuid(),
  email         citext NOT NULL UNIQUE,
  password_hash text   NOT NULL,
  display_name  text   NOT NULL,
  platform_role text   NOT NULL DEFAULT 'USER'   CHECK (platform_role IN ('USER','ADMIN')),
  status        text   NOT NULL DEFAULT 'ACTIVE' CHECK (status IN ('ACTIVE','DISABLED','DELETED')),
  preferences   jsonb  NOT NULL DEFAULT '{}',
  created_at    timestamptz NOT NULL DEFAULT now(),
  updated_at    timestamptz NOT NULL DEFAULT now()
);

CREATE TABLE projects (
  id              uuid PRIMARY KEY DEFAULT gen_random_uuid(),
  owner_id        uuid NOT NULL REFERENCES users(id),
  name            text NOT NULL CHECK (length(name) BETWEEN 1 AND 200),
  research_topic  text,
  research_domain text,
  description     text,
  status          text NOT NULL DEFAULT 'ACTIVE' CHECK (status IN ('ACTIVE','ARCHIVED','PENDING_DELETION')),
  settings        jsonb NOT NULL DEFAULT '{}',
  version         bigint NOT NULL DEFAULT 0,
  created_at      timestamptz NOT NULL DEFAULT now(),
  updated_at      timestamptz NOT NULL DEFAULT now(),
  deleted_at      timestamptz
);
CREATE INDEX ix_projects_owner ON projects(owner_id, status);

CREATE TABLE project_members (
  project_id uuid NOT NULL REFERENCES projects(id) ON DELETE CASCADE,
  user_id    uuid NOT NULL REFERENCES users(id),
  role       text NOT NULL CHECK (role IN ('OWNER','EDITOR','VIEWER')),
  added_at   timestamptz NOT NULL DEFAULT now(),
  PRIMARY KEY (project_id, user_id)
);
CREATE INDEX ix_members_user ON project_members(user_id);

-- Agent catalog (global, developer managed)
CREATE TABLE agents (
  id                 text PRIMARY KEY CHECK (id ~ '^[a-z][a-z0-9-]{2,63}$'),
  name               text NOT NULL,
  description        text NOT NULL,
  enabled            boolean NOT NULL DEFAULT false,
  current_version_id uuid,
  created_at         timestamptz NOT NULL DEFAULT now(),
  updated_at         timestamptz NOT NULL DEFAULT now()
);

CREATE TABLE agent_versions (
  id               uuid PRIMARY KEY DEFAULT gen_random_uuid(),
  agent_id         text NOT NULL REFERENCES agents(id),
  version          text NOT NULL,
  status           text NOT NULL CHECK (status IN ('DRAFT','PUBLISHED','DEPRECATED','RETIRED')),
  role             text NOT NULL,
  instructions     text NOT NULL,
  input_schema     jsonb NOT NULL,
  output_schema    jsonb NOT NULL,
  model_config     jsonb NOT NULL,
  execution_config jsonb NOT NULL,
  prerequisites    jsonb NOT NULL DEFAULT '[]',
  manifest_sha256  char(64) NOT NULL,
  published_at     timestamptz,
  created_at       timestamptz NOT NULL DEFAULT now(),
  UNIQUE (agent_id, version),
  UNIQUE (agent_id, id)
);
ALTER TABLE agents ADD CONSTRAINT fk_agents_current_version
  FOREIGN KEY (id, current_version_id) REFERENCES agent_versions(agent_id, id)
  DEFERRABLE INITIALLY DEFERRED;

CREATE TABLE agent_version_capabilities (
  agent_version_id uuid NOT NULL REFERENCES agent_versions(id) ON DELETE CASCADE,
  capability       text NOT NULL,
  PRIMARY KEY (agent_version_id, capability)
);
CREATE INDEX ix_avc_capability ON agent_version_capabilities(capability);

CREATE TABLE tools (
  id                 text PRIMARY KEY CHECK (id ~ '^[a-z][a-z0-9_]{2,63}$'),
  name               text NOT NULL,
  description        text NOT NULL,
  version            text NOT NULL,
  side_effect        text NOT NULL CHECK (side_effect IN ('READ_PROJECT','READ_EXTERNAL','COMPUTE','WRITE_ARTIFACT')),
  input_schema       jsonb NOT NULL,
  output_schema      jsonb NOT NULL,
  timeout_ms         integer NOT NULL CHECK (timeout_ms > 0),
  rate_limit_per_min integer NOT NULL CHECK (rate_limit_per_min > 0),
  enabled            boolean NOT NULL DEFAULT true,
  updated_at         timestamptz NOT NULL DEFAULT now()
);

CREATE TABLE agent_tools (
  agent_version_id uuid NOT NULL REFERENCES agent_versions(id) ON DELETE CASCADE,
  tool_id          text NOT NULL REFERENCES tools(id),
  max_calls        integer NOT NULL DEFAULT 20 CHECK (max_calls > 0),
  constraints      jsonb NOT NULL DEFAULT '{}',
  PRIMARY KEY (agent_version_id, tool_id)
);

CREATE TABLE conversations (
  id         uuid PRIMARY KEY DEFAULT gen_random_uuid(),
  project_id uuid NOT NULL REFERENCES projects(id) ON DELETE CASCADE,
  created_by uuid NOT NULL REFERENCES users(id),
  agent_id   text NOT NULL REFERENCES agents(id),
  title      text NOT NULL,
  summary    text,
  summary_through_seq bigint NOT NULL DEFAULT 0,
  created_at timestamptz NOT NULL DEFAULT now(),
  updated_at timestamptz NOT NULL DEFAULT now(),
  UNIQUE (project_id, id)
);
CREATE INDEX ix_conv_list ON conversations(project_id, created_by, updated_at DESC);

CREATE TABLE messages (
  id              uuid PRIMARY KEY DEFAULT gen_random_uuid(),
  project_id      uuid NOT NULL,
  conversation_id uuid NOT NULL,
  seq             bigint NOT NULL,
  author_type     text NOT NULL CHECK (author_type IN ('USER','AGENT','SYSTEM')),
  author_user_id  uuid REFERENCES users(id),
  content         text NOT NULL,
  attachments     jsonb NOT NULL DEFAULT '[]',
  execution_id    uuid,
  created_at      timestamptz NOT NULL DEFAULT now(),
  UNIQUE (conversation_id, seq),
  UNIQUE (project_id, id),
  FOREIGN KEY (project_id, conversation_id) REFERENCES conversations(project_id, id) ON DELETE CASCADE
);

CREATE TABLE recommendation_requests (
  id              uuid PRIMARY KEY DEFAULT gen_random_uuid(),
  project_id      uuid NOT NULL REFERENCES projects(id) ON DELETE CASCADE,
  user_id         uuid NOT NULL REFERENCES users(id),
  request_text    text NOT NULL,
  intent          jsonb,
  analyzer_mode   text CHECK (analyzer_mode IN ('LLM','RULES_FALLBACK')),
  scoring_version text NOT NULL,
  created_at      timestamptz NOT NULL DEFAULT now(),
  UNIQUE (project_id, id)
);

CREATE TABLE recommendations (
  id                uuid PRIMARY KEY DEFAULT gen_random_uuid(),
  project_id        uuid NOT NULL,
  request_id        uuid NOT NULL,
  agent_id          text NOT NULL,
  agent_version_id  uuid NOT NULL,
  rank              integer NOT NULL CHECK (rank > 0),
  score             numeric(5,4) NOT NULL CHECK (score BETWEEN 0 AND 1),
  match_band        text NOT NULL CHECK (match_band IN ('STRONG','POSSIBLE','WEAK')),
  score_components  jsonb NOT NULL,
  reason            text NOT NULL,
  missing_prerequisites jsonb NOT NULL DEFAULT '[]',
  user_decision     text NOT NULL DEFAULT 'PENDING' CHECK (user_decision IN ('PENDING','SELECTED','DISMISSED')),
  decided_at        timestamptz,
  UNIQUE (request_id, agent_id),
  UNIQUE (request_id, rank),
  UNIQUE (project_id, id),
  FOREIGN KEY (project_id, request_id) REFERENCES recommendation_requests(project_id, id) ON DELETE CASCADE,
  FOREIGN KEY (agent_id, agent_version_id) REFERENCES agent_versions(agent_id, id)
);

CREATE TABLE agent_executions (
  id                uuid PRIMARY KEY DEFAULT gen_random_uuid(),
  project_id        uuid NOT NULL REFERENCES projects(id) ON DELETE CASCADE,
  conversation_id   uuid NOT NULL,
  requested_by      uuid NOT NULL REFERENCES users(id),
  agent_id          text NOT NULL,
  agent_version_id  uuid NOT NULL,
  recommendation_id uuid,
  resumed_from_id   uuid,
  status            text NOT NULL CHECK (status IN
                      ('CREATED','QUEUED','RUNNING','WAITING_FOR_USER','COMPLETED','FAILED','CANCELLED')),
  input             jsonb NOT NULL,
  context_manifest  jsonb,
  pending_question  jsonb,
  user_response     jsonb,
  idempotency_key   text NOT NULL,
  request_hash      char(64) NOT NULL,
  attempt_count     integer NOT NULL DEFAULT 0,
  max_attempts      integer NOT NULL DEFAULT 3,
  cancel_requested_at timestamptz,
  deadline_at       timestamptz,
  wait_expires_at   timestamptz,
  error_code        text,
  error_message     text,
  version           bigint NOT NULL DEFAULT 0,
  created_at        timestamptz NOT NULL DEFAULT now(),
  queued_at         timestamptz,
  started_at        timestamptz,
  finished_at       timestamptz,
  UNIQUE (requested_by, idempotency_key),
  UNIQUE (project_id, id),
  FOREIGN KEY (project_id, conversation_id) REFERENCES conversations(project_id, id),
  FOREIGN KEY (agent_id, agent_version_id) REFERENCES agent_versions(agent_id, id),
  FOREIGN KEY (project_id, recommendation_id) REFERENCES recommendations(project_id, id),
  FOREIGN KEY (project_id, resumed_from_id) REFERENCES agent_executions(project_id, id)
);
CREATE INDEX ix_exec_history ON agent_executions(project_id, created_at DESC);
CREATE INDEX ix_exec_active ON agent_executions(requested_by, status)
  WHERE status IN ('CREATED','QUEUED','RUNNING','WAITING_FOR_USER');
ALTER TABLE messages ADD CONSTRAINT fk_messages_execution
  FOREIGN KEY (project_id, execution_id) REFERENCES agent_executions(project_id, id);

CREATE TABLE execution_attempts (
  id               uuid PRIMARY KEY DEFAULT gen_random_uuid(),
  execution_id     uuid NOT NULL REFERENCES agent_executions(id) ON DELETE CASCADE,
  attempt_no       integer NOT NULL CHECK (attempt_no > 0),
  status           text NOT NULL CHECK (status IN
                     ('RUNNING','SUSPENDED','SUCCEEDED','FAILED','CANCELLED','ABANDONED')),
  worker_id        text NOT NULL,
  lease_expires_at timestamptz NOT NULL,
  checkpoint_ref   text,
  error_class      text,
  error_code       text,
  error_detail     jsonb,
  started_at       timestamptz NOT NULL DEFAULT now(),
  finished_at      timestamptz,
  UNIQUE (execution_id, attempt_no)
);
CREATE UNIQUE INDEX ux_one_running_attempt ON execution_attempts(execution_id) WHERE status = 'RUNNING';
CREATE INDEX ix_attempt_lease ON execution_attempts(lease_expires_at) WHERE status = 'RUNNING';

CREATE TABLE execution_events (
  id           bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
  execution_id uuid NOT NULL REFERENCES agent_executions(id) ON DELETE CASCADE,
  seq          integer NOT NULL,
  event_type   text NOT NULL,
  payload      jsonb NOT NULL,
  created_at   timestamptz NOT NULL DEFAULT now(),
  UNIQUE (execution_id, seq)
);

CREATE TABLE execution_outputs (
  id                uuid PRIMARY KEY DEFAULT gen_random_uuid(),
  project_id        uuid NOT NULL,
  execution_id      uuid NOT NULL UNIQUE,
  schema_id         text NOT NULL,
  payload           jsonb NOT NULL,
  rendered_markdown text NOT NULL,
  validation_report jsonb NOT NULL,
  reuse_status      text NOT NULL DEFAULT 'NOT_SHARED' CHECK (reuse_status IN ('NOT_SHARED','APPROVED','REVOKED')),
  reuse_decided_by  uuid REFERENCES users(id),
  reuse_decided_at  timestamptz,
  created_at        timestamptz NOT NULL DEFAULT now(),
  UNIQUE (project_id, id),
  FOREIGN KEY (project_id, execution_id) REFERENCES agent_executions(project_id, id) ON DELETE CASCADE
);

CREATE TABLE handoff_requests (
  id                  uuid PRIMARY KEY DEFAULT gen_random_uuid(),
  project_id          uuid NOT NULL,
  source_execution_id uuid NOT NULL,
  needed_capability   text NOT NULL,
  suggested_agent_id  text REFERENCES agents(id),
  reason              text NOT NULL,
  proposed_input      jsonb NOT NULL,
  status              text NOT NULL DEFAULT 'PROPOSED' CHECK (status IN
                        ('PROPOSED','ACCEPTED','DECLINED','EXPIRED')),
  target_execution_id uuid,
  decided_by          uuid REFERENCES users(id),
  decided_at          timestamptz,
  created_at          timestamptz NOT NULL DEFAULT now(),
  FOREIGN KEY (project_id, source_execution_id) REFERENCES agent_executions(project_id, id) ON DELETE CASCADE,
  FOREIGN KEY (project_id, target_execution_id) REFERENCES agent_executions(project_id, id)
);
CREATE INDEX ix_handoff_open ON handoff_requests(project_id) WHERE status = 'PROPOSED';

CREATE TABLE tool_execution_logs (
  id             bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
  execution_id   uuid NOT NULL REFERENCES agent_executions(id) ON DELETE CASCADE,
  attempt_no     integer NOT NULL,
  call_id        text NOT NULL,
  tool_id        text NOT NULL REFERENCES tools(id),
  outcome        text NOT NULL CHECK (outcome IN
                   ('OK','DENIED','INVALID_INPUT','INVALID_OUTPUT','TIMEOUT','RATE_LIMITED','ERROR')),
  args_redacted  jsonb NOT NULL,
  result_digest  char(64),
  result_summary jsonb,
  latency_ms     integer NOT NULL,
  cost_micro_usd bigint NOT NULL DEFAULT 0,
  created_at     timestamptz NOT NULL DEFAULT now(),
  UNIQUE (execution_id, attempt_no, call_id)
);

CREATE TABLE llm_usage (
  id             bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
  execution_id   uuid REFERENCES agent_executions(id) ON DELETE SET NULL,
  user_id        uuid NOT NULL REFERENCES users(id),
  purpose        text NOT NULL,
  provider       text NOT NULL,
  model          text NOT NULL,
  input_tokens   integer NOT NULL,
  cached_tokens  integer NOT NULL DEFAULT 0,
  output_tokens  integer NOT NULL,
  cost_micro_usd bigint NOT NULL,
  latency_ms     integer NOT NULL,
  created_at     timestamptz NOT NULL DEFAULT now()
);
CREATE INDEX ix_usage_user_day ON llm_usage(user_id, created_at);

CREATE TABLE project_sources (
  id           uuid PRIMARY KEY DEFAULT gen_random_uuid(),
  project_id   uuid NOT NULL REFERENCES projects(id) ON DELETE CASCADE,
  source_type  text NOT NULL CHECK (source_type IN ('PAPER','DATASET','WEB','OTHER')),
  title        text NOT NULL,
  authors      jsonb NOT NULL DEFAULT '[]',
  publication_year integer,
  venue        text,
  doi          citext,
  url          text,
  external_ids jsonb NOT NULL DEFAULT '{}',
  title_fingerprint text NOT NULL,
  metadata     jsonb NOT NULL DEFAULT '{}',
  verification_status text NOT NULL DEFAULT 'UNVERIFIED' CHECK (verification_status IN
                 ('UNVERIFIED','VERIFIED','MISMATCH','NOT_FOUND','RETRACTED')),
  verified_at  timestamptz,
  inclusion    text NOT NULL DEFAULT 'CANDIDATE' CHECK (inclusion IN ('CANDIDATE','INCLUDED','EXCLUDED')),
  discovered_by_execution_id uuid,
  duplicate_of_id uuid,
  created_at   timestamptz NOT NULL DEFAULT now(),
  UNIQUE (project_id, id),
  FOREIGN KEY (project_id, discovered_by_execution_id) REFERENCES agent_executions(project_id, id),
  FOREIGN KEY (project_id, duplicate_of_id) REFERENCES project_sources(project_id, id)
);
CREATE UNIQUE INDEX ux_source_doi ON project_sources(project_id, doi) WHERE doi IS NOT NULL AND duplicate_of_id IS NULL;
CREATE INDEX ix_source_fp ON project_sources(project_id, title_fingerprint);

CREATE TABLE documents (
  id          uuid PRIMARY KEY DEFAULT gen_random_uuid(),
  project_id  uuid NOT NULL REFERENCES projects(id) ON DELETE CASCADE,
  uploaded_by uuid NOT NULL REFERENCES users(id),
  source_id   uuid,
  filename    text NOT NULL,
  current_version_id uuid,
  status      text NOT NULL DEFAULT 'PENDING_UPLOAD' CHECK (status IN
                ('PENDING_UPLOAD','UPLOADED','PROCESSING','READY','PARTIAL','FAILED','DELETING')),
  created_at  timestamptz NOT NULL DEFAULT now(),
  deleted_at  timestamptz,
  UNIQUE (project_id, id),
  FOREIGN KEY (project_id, source_id) REFERENCES project_sources(project_id, id)
);
CREATE INDEX ix_doc_list ON documents(project_id, created_at DESC) WHERE deleted_at IS NULL;

CREATE TABLE document_versions (
  id          uuid PRIMARY KEY DEFAULT gen_random_uuid(),
  project_id  uuid NOT NULL,
  document_id uuid NOT NULL,
  version_no  integer NOT NULL,
  object_key  text NOT NULL UNIQUE,
  sha256      char(64) NOT NULL,
  size_bytes  bigint NOT NULL CHECK (size_bytes > 0),
  mime_type   text NOT NULL,
  page_count  integer,
  extracted_text_key text,
  extracted_metadata jsonb NOT NULL DEFAULT '{}',
  quality_report     jsonb NOT NULL DEFAULT '{}',
  pipeline_version   text,
  created_at  timestamptz NOT NULL DEFAULT now(),
  UNIQUE (document_id, version_no),
  UNIQUE (project_id, id),
  FOREIGN KEY (project_id, document_id) REFERENCES documents(project_id, id) ON DELETE CASCADE
);
CREATE INDEX ix_docver_hash ON document_versions(project_id, sha256);
ALTER TABLE documents ADD CONSTRAINT fk_doc_current_version
  FOREIGN KEY (project_id, current_version_id) REFERENCES document_versions(project_id, id)
  DEFERRABLE INITIALLY DEFERRED;

CREATE TABLE ingestion_jobs (
  id                  uuid PRIMARY KEY DEFAULT gen_random_uuid(),
  project_id          uuid NOT NULL,
  document_version_id uuid NOT NULL,
  status              text NOT NULL CHECK (status IN ('QUEUED','RUNNING','SUCCEEDED','FAILED','CANCELLED')),
  stage               text NOT NULL DEFAULT 'VALIDATE',
  attempt_count       integer NOT NULL DEFAULT 0,
  lease_expires_at    timestamptz,
  error_code          text,
  created_at          timestamptz NOT NULL DEFAULT now(),
  finished_at         timestamptz,
  FOREIGN KEY (project_id, document_version_id) REFERENCES document_versions(project_id, id) ON DELETE CASCADE
);

CREATE TABLE document_chunks (
  id                  uuid PRIMARY KEY DEFAULT gen_random_uuid(),
  project_id          uuid NOT NULL,
  document_version_id uuid NOT NULL,
  ordinal             integer NOT NULL,
  chunk_type          text NOT NULL CHECK (chunk_type IN ('TEXT','TABLE','ABSTRACT','CAPTION','REFERENCE')),
  section_path        text,
  page_start          integer NOT NULL,
  page_end            integer NOT NULL,
  content             text NOT NULL,
  token_count         integer NOT NULL,
  locator             jsonb NOT NULL DEFAULT '{}',
  active              boolean NOT NULL DEFAULT true,
  tsv                 tsvector GENERATED ALWAYS AS (to_tsvector('english', content)) STORED,
  UNIQUE (document_version_id, ordinal),
  UNIQUE (project_id, id),
  CHECK (page_end >= page_start),
  FOREIGN KEY (project_id, document_version_id) REFERENCES document_versions(project_id, id) ON DELETE CASCADE
);
CREATE INDEX ix_chunk_tsv ON document_chunks USING gin (tsv);
CREATE INDEX ix_chunk_scope ON document_chunks(project_id, document_version_id) WHERE active;

CREATE TABLE chunk_embeddings (
  chunk_id        uuid NOT NULL,
  project_id      uuid NOT NULL,
  embedding_model text NOT NULL,
  embedding       vector(1024) NOT NULL,
  created_at      timestamptz NOT NULL DEFAULT now(),
  PRIMARY KEY (chunk_id, embedding_model),
  FOREIGN KEY (project_id, chunk_id) REFERENCES document_chunks(project_id, id) ON DELETE CASCADE
);
CREATE INDEX ix_emb_project ON chunk_embeddings(project_id, embedding_model);
CREATE INDEX ix_emb_hnsw ON chunk_embeddings USING hnsw (embedding vector_cosine_ops);

CREATE TABLE research_findings (
  id            uuid PRIMARY KEY DEFAULT gen_random_uuid(),
  project_id    uuid NOT NULL REFERENCES projects(id) ON DELETE CASCADE,
  execution_id  uuid,
  created_by_user_id uuid REFERENCES users(id),
  finding_type  text NOT NULL CHECK (finding_type IN ('SUPPORTED','INTERPRETATION','HYPOTHESIS','UNVERIFIED')),
  category      text NOT NULL,
  statement     text NOT NULL,
  attributes    jsonb NOT NULL DEFAULT '{}',
  review_status text NOT NULL DEFAULT 'PROPOSED' CHECK (review_status IN
                  ('PROPOSED','APPROVED','REJECTED','SUPERSEDED')),
  stale         boolean NOT NULL DEFAULT false,
  reviewed_by   uuid REFERENCES users(id),
  reviewed_at   timestamptz,
  review_note   text,
  supersedes_id uuid,
  version       bigint NOT NULL DEFAULT 0,
  created_at    timestamptz NOT NULL DEFAULT now(),
  tsv           tsvector GENERATED ALWAYS AS (to_tsvector('english', statement)) STORED,
  UNIQUE (project_id, id),
  CHECK (execution_id IS NOT NULL OR created_by_user_id IS NOT NULL),
  CHECK (review_status NOT IN ('APPROVED','REJECTED') OR (reviewed_by IS NOT NULL AND reviewed_at IS NOT NULL)),
  FOREIGN KEY (project_id, execution_id) REFERENCES agent_executions(project_id, id),
  FOREIGN KEY (project_id, supersedes_id) REFERENCES research_findings(project_id, id)
);
CREATE INDEX ix_find_review ON research_findings(project_id, review_status, finding_type);
CREATE INDEX ix_find_tsv ON research_findings USING gin (tsv);

CREATE TABLE finding_evidence (
  id           uuid PRIMARY KEY DEFAULT gen_random_uuid(),
  project_id   uuid NOT NULL,
  finding_id   uuid NOT NULL,
  chunk_id     uuid,
  source_id    uuid,
  relation     text NOT NULL CHECK (relation IN ('SUPPORTS','CONTRADICTS','CONTEXT')),
  quote        text NOT NULL,
  quote_sha256 char(64) NOT NULL,
  page_number  integer,
  section      text,
  quote_located boolean NOT NULL,
  support_verdict text NOT NULL DEFAULT 'UNCHECKED' CHECK (support_verdict IN
                    ('SUPPORTS','PARTIAL','CONTRADICTS','NOT_ADDRESSED','UNCHECKED')),
  verifier     jsonb NOT NULL DEFAULT '{}',
  created_at   timestamptz NOT NULL DEFAULT now(),
  CHECK (chunk_id IS NOT NULL OR source_id IS NOT NULL),
  FOREIGN KEY (project_id, finding_id) REFERENCES research_findings(project_id, id) ON DELETE CASCADE,
  FOREIGN KEY (project_id, chunk_id) REFERENCES document_chunks(project_id, id),
  FOREIGN KEY (project_id, source_id) REFERENCES project_sources(project_id, id)
);
CREATE INDEX ix_evidence_finding ON finding_evidence(finding_id);
CREATE INDEX ix_evidence_chunk ON finding_evidence(chunk_id);

CREATE TABLE project_notes (
  id         uuid PRIMARY KEY DEFAULT gen_random_uuid(),
  project_id uuid NOT NULL REFERENCES projects(id) ON DELETE CASCADE,
  author_id  uuid NOT NULL REFERENCES users(id),
  title      text NOT NULL,
  body       text NOT NULL,
  visible_to_agents boolean NOT NULL DEFAULT true,
  message_ref_id uuid,
  created_at timestamptz NOT NULL DEFAULT now(),
  updated_at timestamptz NOT NULL DEFAULT now(),
  FOREIGN KEY (project_id, message_ref_id) REFERENCES messages(project_id, id)
);
CREATE INDEX ix_notes_project ON project_notes(project_id, updated_at DESC);

CREATE TABLE outbox_events (
  id               bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
  stream           text NOT NULL,
  aggregate_id     uuid NOT NULL,
  payload          jsonb NOT NULL,
  available_at     timestamptz NOT NULL DEFAULT now(),
  published_at     timestamptz,
  publish_attempts integer NOT NULL DEFAULT 0
);
CREATE INDEX ix_outbox_pending ON outbox_events(available_at) WHERE published_at IS NULL;

CREATE TABLE audit_log (
  id          bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
  occurred_at timestamptz NOT NULL DEFAULT now(),
  actor_type  text NOT NULL CHECK (actor_type IN ('USER','SERVICE','SYSTEM')),
  actor_id    text NOT NULL,
  project_id  uuid,
  action      text NOT NULL,
  target_type text NOT NULL,
  target_id   text NOT NULL,
  outcome     text NOT NULL CHECK (outcome IN ('ALLOWED','DENIED')),
  detail      jsonb NOT NULL DEFAULT '{}',
  trace_id    text
);
CREATE INDEX ix_audit_project ON audit_log(project_id, occurred_at DESC);
