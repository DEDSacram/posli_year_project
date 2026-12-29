-- V19__chat_offers_system.sql — strukturované nabídky ceny a systémové zprávy v chatu
-- kind: user = běžná zpráva, offer = nabídka konkrétní ceny, system = událost obchodu
-- (přijetí nabídky, rezervace, dokončení prodeje).
ALTER TABLE messages ADD COLUMN IF NOT EXISTS kind VARCHAR(16) NOT NULL DEFAULT 'user';
ALTER TABLE messages DROP CONSTRAINT IF EXISTS messages_kind_check;
ALTER TABLE messages ADD CONSTRAINT messages_kind_check
  CHECK (kind IN ('user', 'offer', 'system'));

ALTER TABLE messages ADD COLUMN IF NOT EXISTS offer_price_czk NUMERIC(11,2);
ALTER TABLE messages ADD COLUMN IF NOT EXISTS offer_status VARCHAR(16);
ALTER TABLE messages ADD COLUMN IF NOT EXISTS offer_accepted_at TIMESTAMPTZ;

ALTER TABLE messages DROP CONSTRAINT IF EXISTS messages_offer_status_check;
ALTER TABLE messages ADD CONSTRAINT messages_offer_status_check
  CHECK (offer_status IS NULL OR offer_status IN ('pending', 'accepted', 'rejected'));

CREATE INDEX IF NOT EXISTS messages_conv_kind_idx ON messages(conversation_id, kind, id);
