-- Body equality alone cannot identify a publication/version. Existing rows have no
-- reliable registration evidence; retain them without guessing or rewriting content.
ALTER TABLE asset_content_versions DROP CONSTRAINT ux_content_identity;
ALTER TABLE asset_content_versions ADD COLUMN registration_hash varchar(64);
ALTER TABLE asset_content_versions ADD COLUMN registration_identity jsonb;
ALTER TABLE asset_content_versions ADD CONSTRAINT ck_content_registration CHECK (
    (registration_hash IS NULL AND registration_identity IS NULL)
    OR (registration_hash IS NOT NULL AND registration_hash ~ '^[0-9a-f]{64}$'
        AND registration_identity IS NOT NULL AND jsonb_typeof(registration_identity)='object')
);
CREATE UNIQUE INDEX ux_content_registration ON asset_content_versions(asset_id,registration_hash)
    WHERE registration_hash IS NOT NULL;
CREATE INDEX ix_content_body_hash ON asset_content_versions(asset_id,content_hash);
