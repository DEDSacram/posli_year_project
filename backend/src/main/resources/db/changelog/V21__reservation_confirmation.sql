-- V21__reservation_confirmation.sql — potvrzení rezervace prodejcem
-- Buyer "Koupit nyní" vytvoří rezervaci (čeká na potvrzení prodejcem).
-- Prodejce ji potvrdí přiřazením rezervace / přijetím nabídky; na hlavní
-- stránce (search/feed) se zobrazuje jen potvrzená rezervace.
ALTER TABLE transactions ADD COLUMN IF NOT EXISTS confirmed_at TIMESTAMPTZ;
-- Starší existující rezervace považujeme za potvrzené, aby se neztratily.
UPDATE transactions SET confirmed_at = now() WHERE status = 'reserved' AND confirmed_at IS NULL;
CREATE INDEX IF NOT EXISTS transactions_confirmed_reserved_idx
  ON transactions(listing_id) WHERE status = 'reserved' AND confirmed_at IS NOT NULL;
