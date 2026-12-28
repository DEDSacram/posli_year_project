-- V17__image_variants.sql — tri velikosti fotek inzerátu (thumb/medium/full).
-- thumb_data/medium_data jsou nullable: stare radky zustavaji platne a chybějící
-- varianty se doplní lazy pri prvním pozadavku (viz ListingService.getImage).
ALTER TABLE listing_images ADD COLUMN thumb_data BYTEA;
ALTER TABLE listing_images ADD COLUMN medium_data BYTEA;
-- Rozměry plné fotky pro frontend (aspect-ratio placeholder bez skoku layoutu).
ALTER TABLE listing_images ADD COLUMN width INT;
ALTER TABLE listing_images ADD COLUMN height INT;
-- Seznamové dotazy filtrují podle listing_id — bez indexu to byl sequential scan.
CREATE INDEX IF NOT EXISTS listing_images_listing_idx ON listing_images(listing_id);
