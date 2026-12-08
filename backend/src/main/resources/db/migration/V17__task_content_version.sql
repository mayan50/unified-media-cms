-- Live ownership and historical evidence are separate. Deletion clears only the
-- live pointer, never the recorded version identity or the processing history.
ALTER TABLE pipeline_tasks ADD COLUMN content_version_id uuid;
ALTER TABLE pipeline_tasks ADD COLUMN content_version_snapshot jsonb;
ALTER TABLE pipeline_tasks ADD CONSTRAINT fk_task_content_owner
    FOREIGN KEY(content_version_id,asset_id) REFERENCES asset_content_versions(id,asset_id)
    ON DELETE SET NULL (content_version_id);
ALTER TABLE pipeline_tasks ADD CONSTRAINT ck_task_content_snapshot CHECK (
    (content_version_id IS NULL OR asset_id IS NOT NULL)
    AND (content_version_snapshot IS NULL OR jsonb_typeof(content_version_snapshot)='object')
);
CREATE INDEX ix_task_content_version ON pipeline_tasks(content_version_id) WHERE content_version_id IS NOT NULL;
