-- Additive provenance only. Existing images and legacy style fields remain untouched.
ALTER TABLE asset_attachments ADD COLUMN generated_cover_recipe jsonb;
