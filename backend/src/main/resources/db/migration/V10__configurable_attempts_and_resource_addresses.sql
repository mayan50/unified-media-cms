-- Keep configured counts, original addresses and existing business records intact.
ALTER TABLE pipeline_task_node_logs DROP CONSTRAINT pipeline_task_node_logs_execution_try_limit_check;
ALTER TABLE pipeline_task_node_logs ADD CONSTRAINT pipeline_task_node_logs_execution_try_limit_check
    CHECK (execution_try_limit >= 1);

ALTER TABLE pipeline_tasks DROP CONSTRAINT uk_task_run_filepath;
ALTER TABLE pipeline_jobs ALTER COLUMN input_path TYPE text;
ALTER TABLE pipeline_runs ALTER COLUMN input_path_snapshot TYPE text;
ALTER TABLE pipeline_tasks ALTER COLUMN file_path TYPE text;
ALTER TABLE asset_files ALTER COLUMN remote_path TYPE text;
ALTER TABLE asset_attachments ALTER COLUMN relative_path TYPE text;
ALTER TABLE trash_files ALTER COLUMN file_path TYPE text;
ALTER TABLE storage_routings ALTER COLUMN output_directory TYPE text;
ALTER TABLE assets ALTER COLUMN cover_url TYPE text;

-- Fixed UTF-8 encoding makes this deterministic. No extension or credential is required.
-- The full original address is retained; this key is only for bounded-size uniqueness indexing.
CREATE FUNCTION cms_resource_address_key(value text) RETURNS bytea
    LANGUAGE sql IMMUTABLE STRICT PARALLEL SAFE
    AS $$ SELECT sha256(convert_to(value, 'UTF8')) $$;
CREATE UNIQUE INDEX uk_task_run_filepath
    ON pipeline_tasks (run_id, cms_resource_address_key(file_path));
