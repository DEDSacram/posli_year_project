-- V20__buyer_reviews.sql — oboustranné hodnocení: kupující hodnotí prodejce,
-- prodejce hodnotí kupujícího. Původní UNIQUE(transaction_id) bránil druhé
-- recenzi stejné transakce; nově je unikátní dvojice (transakce, hodnotící).
ALTER TABLE reviews DROP CONSTRAINT IF EXISTS reviews_transaction_id_key;

ALTER TABLE reviews ADD COLUMN IF NOT EXISTS reviewee_role VARCHAR(10) NOT NULL DEFAULT 'seller';
ALTER TABLE reviews DROP CONSTRAINT IF EXISTS reviews_reviewee_role_check;
ALTER TABLE reviews ADD CONSTRAINT reviews_reviewee_role_check
  CHECK (reviewee_role IN ('seller', 'buyer'));

CREATE UNIQUE INDEX IF NOT EXISTS reviews_one_per_reviewer_tx
  ON reviews(transaction_id, reviewer_id);
CREATE INDEX IF NOT EXISTS reviews_reviewee_role_idx
  ON reviews(reviewee_id, reviewee_role, moderation_status, id DESC);
