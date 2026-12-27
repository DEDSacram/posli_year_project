-- V16__listing_dac7_index.sql — index pro roční agregaci inzerátů (DAC7 gate)
CREATE INDEX IF NOT EXISTS listings_seller_created_idx ON listings(seller_id, created_at);
