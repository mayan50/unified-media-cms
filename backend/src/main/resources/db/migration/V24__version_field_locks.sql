ALTER TABLE asset_content_versions ADD COLUMN locked_fields jsonb NOT NULL DEFAULT '[]'::jsonb,
    ADD CONSTRAINT ck_version_locked_fields_array CHECK (jsonb_typeof(locked_fields)='array');

-- Freeze the old effective locks once. Runtime never inherits another edition's locks.
UPDATE asset_content_versions v SET locked_fields=COALESCE((
    SELECT jsonb_agg(DISTINCT field) FROM (
        SELECT jsonb_array_elements(COALESCE(a.locked_fields,'[]'::jsonb)) AS field
        FROM assets a WHERE a.id=v.asset_id
        UNION
        SELECT jsonb_array_elements(COALESCE(b.locked_fields,'[]'::jsonb)) AS field
        FROM book_details b WHERE b.asset_id=v.asset_id
    ) locks
), '[]'::jsonb);
