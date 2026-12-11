-- V13__nullable_tax_profile.sql — daňový profil může vzniknout před vyplněním údajů
--
-- Nahrání dokladu totožnosti (uploadIdDocument) zakládá profil dřív, než má
-- prodejce vyplněné daňové údaje. Původně se proto ukládaly placeholdery "—",
-- aby šlo obejít NOT NULL constrainty — ty se odebraly. Úplnost polí hlídá
-- aplikace (SellerService.validateForType / requirePublishable, DAC7_PROFILE_REQUIRED),
-- ne databázové omezení. Existující řádky s placeholdery "—" zůstávají;
-- aplikace je při validaci považuje za chybějící.
ALTER TABLE seller_tax_profile
  ALTER COLUMN full_name DROP NOT NULL,
  ALTER COLUMN date_of_birth DROP NOT NULL,
  ALTER COLUMN street DROP NOT NULL,
  ALTER COLUMN city DROP NOT NULL,
  ALTER COLUMN postal_code DROP NOT NULL,
  ALTER COLUMN country DROP NOT NULL,
  ALTER COLUMN iban DROP NOT NULL;
