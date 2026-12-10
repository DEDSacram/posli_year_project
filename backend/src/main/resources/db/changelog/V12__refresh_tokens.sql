-- V12__refresh_tokens.sql — serverová evidence refresh tokenů
--
-- Refresh tokeny jsou nově rotující a odvolatelné: tabulka drží jen SHA-256 hash
-- tokenu (nikdy token samotný), jeho jti, rodinu (family) pro detekci reuse
-- a případné revoked_at / replaced_by_jti. Staré stateless refresh tokeny
-- bez jti po nasazení této migrace přestanou fungovat (uživatel se přihlásí znovu).
CREATE TABLE IF NOT EXISTS refresh_tokens (
  id              BIGSERIAL PRIMARY KEY,
  user_id         BIGINT NOT NULL REFERENCES users(id) ON DELETE CASCADE,
  jti             VARCHAR(64) NOT NULL UNIQUE,
  token_hash      VARCHAR(64) NOT NULL,
  family_id       VARCHAR(64) NOT NULL,
  expires_at      TIMESTAMPTZ NOT NULL,
  revoked_at      TIMESTAMPTZ,
  replaced_by_jti VARCHAR(64),
  created_at      TIMESTAMPTZ NOT NULL DEFAULT now()
);

CREATE INDEX IF NOT EXISTS refresh_tokens_user_idx ON refresh_tokens(user_id);
CREATE INDEX IF NOT EXISTS refresh_tokens_family_idx ON refresh_tokens(family_id);
