-- V11__data_encryption_keys.sql — envelope šifrování DEK/KEK
--
-- DEK (data encryption key) šifruje data v seller_tax_profile; v tabulce je uložen
-- jen jako zabalený (wrapped_dek) klíčem v HashiCorp Vault Transit (KEK). Plaintext
-- DEK existuje jen v paměti aplikace (cache s TTL 5 minut).
--
-- Maximálně jeden aktivní DEK na doménu (partial unique index). Staré DEK-y se
-- po rotaci archivují jako 'retired' (hlavička blobu [key_id|IV|ct] umožňuje
-- došifrovat i data zapsaná starým DEK-em). První DEK vloží aplikace při prvním
-- startu (bootstrap přes Vault transit/encrypt).
CREATE TABLE IF NOT EXISTS data_encryption_keys (
  id            BIGSERIAL PRIMARY KEY,
  domain        VARCHAR(64)  NOT NULL CHECK (domain = 'seller_profile'),
  wrapped_dek   BYTEA        NOT NULL, -- zabalený DEK, NIKDY plaintext
  status        VARCHAR(16)  NOT NULL CHECK (status IN ('active', 'retired', 'destroyed')),
  rotated_from  BIGINT       REFERENCES data_encryption_keys(id),
  created_at    TIMESTAMPTZ  NOT NULL DEFAULT now()
);

-- max. 1 aktivní DEK na doménu
CREATE UNIQUE INDEX IF NOT EXISTS uq_active_dek_per_domain ON data_encryption_keys(domain)
  WHERE status = 'active';

CREATE INDEX IF NOT EXISTS ix_dek_domain_status ON data_encryption_keys(domain, status);