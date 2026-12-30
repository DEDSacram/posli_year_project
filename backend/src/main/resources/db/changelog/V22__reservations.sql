-- V22__reservations.sql — rezervace oddělená od transakcí.
-- Rezervace je dočasný stav zájmu o inzerát (pending/confirmed/cancelled/expired/completed),
-- transakce vzniká až dokončením potvrzené rezervace a nese jen completed/withdrawn.
CREATE TABLE reservations (
  id BIGSERIAL PRIMARY KEY,
  listing_id BIGINT NOT NULL REFERENCES listings(id),
  buyer_id BIGINT NOT NULL REFERENCES users(id),
  seller_id BIGINT NOT NULL REFERENCES users(id),
  price_czk NUMERIC(11,2) NOT NULL,
  status TEXT NOT NULL DEFAULT 'pending'
    CONSTRAINT reservations_status_check
    CHECK (status IN ('pending', 'confirmed', 'cancelled', 'expired', 'completed')),
  seller_type_snapshot TEXT NOT NULL,
  created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
  confirmed_at TIMESTAMPTZ,
  expires_at TIMESTAMPTZ,
  closed_at TIMESTAMPTZ
);

-- Jedna aktivní (pending/confirmed) rezervace na dvojici inzerát–kupec.
CREATE UNIQUE INDEX reservations_one_active_per_buyer_listing
  ON reservations(listing_id, buyer_id) WHERE status IN ('pending', 'confirmed');
-- Nejvýše jedna potvrzená rezervace na inzerát (DB pojistka proti závodu).
CREATE UNIQUE INDEX reservations_one_confirmed_per_listing
  ON reservations(listing_id) WHERE status = 'confirmed';
CREATE INDEX reservations_listing_status_idx ON reservations(listing_id, status);
CREATE INDEX reservations_buyer_status_idx ON reservations(buyer_id, status);
CREATE INDEX reservations_seller_status_idx ON reservations(seller_id, status);
CREATE INDEX reservations_expiry_idx ON reservations(status, expires_at)
  WHERE status IN ('pending', 'confirmed');

-- Převod stávajících otevřených rezervací z transakcí.
INSERT INTO reservations (
  listing_id, buyer_id, seller_id, price_czk, status, seller_type_snapshot,
  created_at, confirmed_at, expires_at
)
SELECT listing_id, buyer_id, seller_id, price_czk,
       CASE WHEN confirmed_at IS NULL THEN 'pending' ELSE 'confirmed' END,
       seller_type_snapshot,
       COALESCE(confirmed_at, now()),
       CASE WHEN confirmed_at IS NULL THEN NULL ELSE confirmed_at END,
       CASE WHEN confirmed_at IS NULL
            THEN now() + interval '48 hours'
            ELSE now() + interval '7 days' END
FROM (
  SELECT t.*, row_number() OVER (
    PARTITION BY listing_id
    ORDER BY (confirmed_at IS NOT NULL) DESC, id DESC
  ) AS rn
  FROM transactions t
  WHERE status = 'reserved'
) ranked
WHERE rn = 1;

-- Zrušené a převedené rezervace z transakcí zmizí (recenze visí jen na completed).
DELETE FROM transactions t
WHERE t.status = 'cancelled'
  AND NOT EXISTS (SELECT 1 FROM reviews r WHERE r.transaction_id = t.id);
DELETE FROM transactions t
WHERE t.status = 'reserved'
  AND NOT EXISTS (SELECT 1 FROM reviews r WHERE r.transaction_id = t.id);

-- Transakce = jen skutečně dokončené obchody a odstoupení od smlouvy.
DROP INDEX IF EXISTS transactions_one_reserved_per_buyer_listing;
DROP INDEX IF EXISTS transactions_confirmed_reserved_idx;
ALTER TABLE transactions ALTER COLUMN status DROP DEFAULT;
ALTER TABLE transactions DROP CONSTRAINT IF EXISTS transactions_status_check;
ALTER TABLE transactions
  ADD CONSTRAINT transactions_status_check CHECK (status IN ('completed', 'withdrawn'));
