-- Confirmation is separate from immutable execution results. A new attempt/outcome has a new fingerprint.
CREATE FUNCTION cms_task_warning_fingerprint(attempt integer, outcome jsonb, message text)
RETURNS text LANGUAGE sql IMMUTABLE PARALLEL SAFE
AS $$ SELECT md5(jsonb_build_array(attempt, outcome, message)::text) $$;

CREATE TABLE pipeline_task_warning_acknowledgements (
    id uuid PRIMARY KEY,
    task_id uuid NOT NULL REFERENCES pipeline_tasks(id) ON DELETE CASCADE,
    fingerprint varchar(32) NOT NULL,
    task_attempt_no integer NOT NULL,
    outcome jsonb,
    error_message text,
    acknowledged_at timestamp NOT NULL DEFAULT CURRENT_TIMESTAMP,
    UNIQUE(task_id, fingerprint)
);
