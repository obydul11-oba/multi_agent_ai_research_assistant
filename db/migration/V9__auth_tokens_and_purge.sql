-- V9 (U21): email verification and password reset (blueprint Ch.25.1 "email verification; password reset with
-- single-use tokens"; Ch.27.1 step 1), which the Appendix B schema lacks (PROGRESS A5, D97).
--
-- users.email_verified_at: when the address was confirmed; NULL until then. Accounts created before V9 count as
--   verified (they could not have verified: the flow did not exist).
-- users.credentials_changed_at: sessions established before this moment are ended on their next request
--   (password reset revokes every session of the account).
-- auth_tokens: one row per emailed link. Only the SHA-256 of the token is stored, never the token; a token is
--   single use (used_at), expires, and issuing a new one of the same purpose voids the unused ones.

ALTER TABLE users ADD COLUMN email_verified_at timestamptz;
ALTER TABLE users ADD COLUMN credentials_changed_at timestamptz;
UPDATE users SET email_verified_at = created_at WHERE email_verified_at IS NULL;

CREATE TABLE auth_tokens (
  id          uuid PRIMARY KEY DEFAULT gen_random_uuid(),
  user_id     uuid NOT NULL REFERENCES users(id) ON DELETE CASCADE,
  purpose     text NOT NULL CHECK (purpose IN ('VERIFY_EMAIL', 'RESET_PASSWORD')),
  token_hash  char(64) NOT NULL UNIQUE,
  expires_at  timestamptz NOT NULL,
  used_at     timestamptz,
  created_at  timestamptz NOT NULL DEFAULT now()
);
CREATE INDEX ix_auth_tokens_user ON auth_tokens(user_id, purpose) WHERE used_at IS NULL;
CREATE INDEX ix_auth_tokens_expiry ON auth_tokens(expires_at);

-- The project purge job (Ch.17.8) looks for projects past their recovery window.
CREATE INDEX ix_projects_purge ON projects(deleted_at) WHERE deleted_at IS NOT NULL;
