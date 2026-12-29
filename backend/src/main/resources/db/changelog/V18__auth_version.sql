-- V18__auth_version.sql — verze oprávnění uživatele pro okamžité zneplatnění
-- access i refresh tokenů po změně hesla. Zvyšuje se monotónně, nikdy neresetuje.
ALTER TABLE users
  ADD COLUMN IF NOT EXISTS auth_version BIGINT NOT NULL DEFAULT 0;
