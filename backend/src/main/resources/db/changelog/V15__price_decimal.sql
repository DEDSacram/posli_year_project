ALTER TABLE listings
  ALTER COLUMN price_czk TYPE NUMERIC(11,2) USING price_czk::numeric(11,2);

ALTER TABLE transactions
  ALTER COLUMN price_czk TYPE NUMERIC(11,2) USING price_czk::numeric(11,2);

ALTER TABLE favorites
  ALTER COLUMN price_at_save TYPE NUMERIC(11,2) USING price_at_save::numeric(11,2);

ALTER TABLE notifications
  ALTER COLUMN old_price_czk TYPE NUMERIC(11,2) USING old_price_czk::numeric(11,2),
  ALTER COLUMN new_price_czk TYPE NUMERIC(11,2) USING new_price_czk::numeric(11,2);
