ALTER TABLE reading_progress ADD COLUMN asset_id uuid;

UPDATE reading_progress p
SET asset_id = f.asset_id
FROM asset_files f
WHERE f.id = p.file_id;

ALTER TABLE reading_progress ALTER COLUMN asset_id SET NOT NULL;
