-- Source selection can precede formal body registration. Its image has an owner
-- (task + exact input), not a remote URL in metadata and not another edition's cover.
CREATE TABLE task_image_staging (
    attachment_id uuid PRIMARY KEY REFERENCES asset_attachments(id) ON DELETE CASCADE,
    task_id uuid UNIQUE REFERENCES pipeline_tasks(id) ON DELETE SET NULL,
    input_content_hash varchar(64) NOT NULL CHECK(input_content_hash ~ '^[0-9a-f]{64}$'),
    created_at timestamp NOT NULL DEFAULT CURRENT_TIMESTAMP
);
CREATE INDEX ix_task_image_staging_orphan ON task_image_staging(task_id) WHERE task_id IS NULL;
