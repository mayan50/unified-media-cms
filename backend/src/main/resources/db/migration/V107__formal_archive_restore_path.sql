ALTER TABLE trash_files ADD COLUMN restore_path TEXT;

CREATE INDEX idx_trash_restore_path
    ON trash_files (storage_node_id, restore_path, expected_content_hash)
    WHERE restore_path IS NOT NULL;
