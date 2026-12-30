-- V24__kyc_in_db.sql — KYC dokumenty zpět do DB jako samostatná šifrovaná tabulka.
-- Objektové úložiště bylo zbytečná infrastruktura navíc: envelope AES-GCM
-- poskytuje stejnou důvěrnost a retenční lifecycle řídí kyc_documents.
ALTER TABLE kyc_documents ADD COLUMN IF NOT EXISTS content_enc BYTEA;
ALTER TABLE kyc_documents DROP COLUMN IF EXISTS object_key;
