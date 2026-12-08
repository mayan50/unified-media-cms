-- Correction retains every version. Registration evidence remains immutable, but
-- two independently registered versions may become siblings after correction.
-- Application registration is serialized by the existing asset owner row lock.
DROP INDEX ux_content_registration;
CREATE INDEX ix_content_registration ON asset_content_versions(asset_id,registration_hash)
    WHERE registration_hash IS NOT NULL;

-- These references move together in one transaction, not as cascading deletes.
ALTER TABLE asset_source_bindings ALTER CONSTRAINT asset_source_bindings_content_version_id_asset_id_fkey
    DEFERRABLE INITIALLY DEFERRED;
ALTER TABLE pipeline_tasks ALTER CONSTRAINT fk_task_content_owner
    DEFERRABLE INITIALLY DEFERRED;
