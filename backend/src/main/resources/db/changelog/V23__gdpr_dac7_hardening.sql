-- V23__gdpr_dac7_hardening.sql — RBAC, email encryption/blind index, KYC object metadata,
-- DAC7 archive schema, audit metadata and retention flags.

-- ---------- RBAC ----------
CREATE TABLE IF NOT EXISTS user_roles (
  user_id BIGINT NOT NULL REFERENCES users(id) ON DELETE CASCADE,
  role TEXT NOT NULL CHECK (role IN ('SUPPORT', 'COMPLIANCE', 'FINANCE', 'ADMIN')),
  PRIMARY KEY (user_id, role)
);
INSERT INTO user_roles (user_id, role)
SELECT id, 'ADMIN' FROM users WHERE is_admin = TRUE
ON CONFLICT DO NOTHING;
ALTER TABLE users DROP COLUMN IF EXISTS is_admin;

-- ---------- GDPR processing restriction ----------
ALTER TABLE users ADD COLUMN IF NOT EXISTS processing_restricted_at TIMESTAMPTZ;

-- ---------- Email encryption + HMAC blind index ----------
-- Legacy plaintext `email` is kept nullable solely until the startup migration
-- has encrypted and indexed existing rows, then it is cleared to NULL.
ALTER TABLE users ALTER COLUMN email DROP NOT NULL;
ALTER TABLE users DROP CONSTRAINT IF EXISTS users_email_key;
ALTER TABLE users ADD COLUMN IF NOT EXISTS email_enc BYTEA;
ALTER TABLE users ADD COLUMN IF NOT EXISTS email_bidx BYTEA;
ALTER TABLE users ADD COLUMN IF NOT EXISTS email_bidx_key_version INT;
CREATE UNIQUE INDEX IF NOT EXISTS users_email_bidx_uq
  ON users(email_bidx) WHERE email_bidx IS NOT NULL;

-- ---------- Encryption key domains / cohorts / cryptographic destruction ----------
ALTER TABLE data_encryption_keys DROP CONSTRAINT IF EXISTS data_encryption_keys_domain_check;
ALTER TABLE data_encryption_keys ADD COLUMN IF NOT EXISTS cohort VARCHAR(32) NOT NULL DEFAULT '';
ALTER TABLE data_encryption_keys ADD COLUMN IF NOT EXISTS destroyed_at TIMESTAMPTZ;
ALTER TABLE data_encryption_keys ALTER COLUMN wrapped_dek DROP NOT NULL;
DROP INDEX IF EXISTS uq_active_dek_per_domain;
CREATE UNIQUE INDEX IF NOT EXISTS uq_active_dek_per_domain_cohort
  ON data_encryption_keys(domain, cohort) WHERE status = 'active';
ALTER TABLE data_encryption_keys
  ADD CONSTRAINT data_encryption_keys_domain_check
  CHECK (domain IN ('seller_profile', 'dac7_archive'));
CREATE INDEX IF NOT EXISTS ix_dek_domain_cohort_status
  ON data_encryption_keys(domain, cohort, status);

-- ---------- KYC documents in object storage (no bytes in DB anymore) ----------
CREATE TABLE IF NOT EXISTS kyc_documents (
  id BIGSERIAL PRIMARY KEY,
  user_id BIGINT NOT NULL REFERENCES users(id),
  object_key TEXT NOT NULL,
  sha256 VARCHAR(64) NOT NULL,
  mime VARCHAR(64) NOT NULL,
  size_bytes BIGINT NOT NULL,
  key_id BIGINT REFERENCES data_encryption_keys(id),
  status VARCHAR(16) NOT NULL DEFAULT 'live' CHECK (status IN ('live', 'archived', 'deleted')),
  created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
  archived_at TIMESTAMPTZ,
  retention_until TIMESTAMPTZ,
  deleted_at TIMESTAMPTZ
);
CREATE INDEX IF NOT EXISTS kyc_documents_user_status_idx ON kyc_documents(user_id, status);
-- Legacy id_doc_bytea stays in the table only until the startup migration has
-- moved all rows to object storage; application code never writes it again.

-- ---------- DAC7 archive (isolated schema, no live-user FKs) ----------
CREATE SCHEMA IF NOT EXISTS archive;
CREATE TABLE IF NOT EXISTS archive.dac7_sellers (
  id BIGSERIAL PRIMARY KEY,
  user_id BIGINT NOT NULL,
  tax_year INT NOT NULL,
  payload_enc BYTEA NOT NULL,
  key_id BIGINT NOT NULL REFERENCES data_encryption_keys(id),
  retention_until TIMESTAMPTZ NOT NULL,
  created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
  updated_at TIMESTAMPTZ NOT NULL DEFAULT now(),
  UNIQUE (user_id, tax_year)
);
CREATE TABLE IF NOT EXISTS archive.dac7_sales (
  id BIGSERIAL PRIMARY KEY,
  transaction_id BIGINT NOT NULL UNIQUE,
  user_id BIGINT NOT NULL,
  tax_year INT NOT NULL,
  payload_enc BYTEA NOT NULL,
  key_id BIGINT NOT NULL REFERENCES data_encryption_keys(id),
  retention_until TIMESTAMPTZ NOT NULL,
  created_at TIMESTAMPTZ NOT NULL DEFAULT now()
);
CREATE INDEX IF NOT EXISTS archive_dac7_sales_user_year_idx
  ON archive.dac7_sales(user_id, tax_year);
CREATE INDEX IF NOT EXISTS archive_dac7_sales_retention_idx
  ON archive.dac7_sales(retention_until);
CREATE INDEX IF NOT EXISTS archive_dac7_sellers_retention_idx
  ON archive.dac7_sellers(retention_until);

-- ---------- Audit log metadata + append-only enforcement ----------
ALTER TABLE audit_log ADD COLUMN IF NOT EXISTS actor_role TEXT;
ALTER TABLE audit_log ADD COLUMN IF NOT EXISTS purpose TEXT;
ALTER TABLE audit_log ADD COLUMN IF NOT EXISTS fields TEXT;
ALTER TABLE audit_log ADD COLUMN IF NOT EXISTS request_id VARCHAR(64);

CREATE OR REPLACE FUNCTION audit_log_append_only() RETURNS trigger AS 'BEGIN RAISE EXCEPTION ''audit_log is append-only''; END;' LANGUAGE plpgsql;
DROP TRIGGER IF EXISTS audit_log_no_update ON audit_log;
CREATE TRIGGER audit_log_no_update
  BEFORE UPDATE OR DELETE ON audit_log
  FOR EACH ROW EXECUTE FUNCTION audit_log_append_only();

-- ---------- Retention query indexes ----------
CREATE INDEX IF NOT EXISTS messages_sender_idx ON messages(sender_id);
CREATE INDEX IF NOT EXISTS conversations_buyer_idx ON conversations(buyer_id);
CREATE INDEX IF NOT EXISTS conversations_seller_idx ON conversations(seller_id);
CREATE INDEX IF NOT EXISTS transactions_retention_idx ON transactions(completed_at) WHERE status = 'completed';
