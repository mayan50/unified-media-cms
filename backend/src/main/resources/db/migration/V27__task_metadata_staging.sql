ALTER TABLE pipeline_tasks ADD COLUMN working_metadata jsonb,
    ADD CONSTRAINT ck_task_working_metadata_object CHECK(working_metadata IS NULL OR jsonb_typeof(working_metadata)='object');
