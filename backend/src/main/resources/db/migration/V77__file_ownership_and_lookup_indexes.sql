-- Preserve existing data; fail on inconsistent ownership instead of silently deleting rows.
ALTER TABLE asset_files ADD CONSTRAINT fk_file_work
    FOREIGN KEY (asset_id) REFERENCES assets(id) ON DELETE RESTRICT;
ALTER TABLE asset_files ADD CONSTRAINT fk_file_storage
    FOREIGN KEY (storage_node_id) REFERENCES storage_nodes(id) ON DELETE RESTRICT;
CREATE INDEX ix_asset_files_work ON asset_files(asset_id);
CREATE INDEX ix_asset_files_storage_path ON asset_files(storage_node_id,remote_path);
CREATE INDEX ix_asset_attachments_storage_path ON asset_attachments(storage_node_id,relative_path);

