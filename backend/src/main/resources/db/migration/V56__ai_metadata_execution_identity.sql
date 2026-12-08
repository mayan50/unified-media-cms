-- Distinguish multiple declared operations owned by the same plugin. Existing rows
-- retain the original plugin purpose so completed runs remain readable.
ALTER TABLE pipeline_ai_metadata ADD COLUMN execution_key VARCHAR(128);
UPDATE pipeline_ai_metadata SET execution_key=consumer;
ALTER TABLE pipeline_ai_metadata ALTER COLUMN execution_key SET NOT NULL;
ALTER TABLE pipeline_ai_metadata DROP CONSTRAINT pipeline_ai_metadata_pkey;
ALTER TABLE pipeline_ai_metadata ADD PRIMARY KEY(task_id,consumer,input_hash,execution_key);
