-- Publication recovery evidence survives owner deletion; these are operation
-- identities, not live foreign keys and not a backup of file bytes.
ALTER TABLE trash_files ADD COLUMN publication_owner_asset_id uuid;
ALTER TABLE trash_files ADD COLUMN publication_owner_version_id uuid;
ALTER TABLE trash_files ADD COLUMN publication_role varchar(64);
ALTER TABLE asset_files ADD COLUMN publication_state varchar(24) NOT NULL DEFAULT 'VALID';
ALTER TABLE asset_files ADD CONSTRAINT ck_file_publication_state
    CHECK(publication_state IN ('VALID','UPDATING','UPDATE_FAILED'));
CREATE INDEX ix_publication_recovery_owner ON trash_files(publication_owner_asset_id)
    WHERE publication_owner_asset_id IS NOT NULL;
