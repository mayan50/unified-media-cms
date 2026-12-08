-- Task-owned evidence is not work metadata. Never store plaintext keys or raw model responses.
CREATE TABLE pipeline_internet_supplements (
    task_id UUID NOT NULL REFERENCES pipeline_tasks(id) ON DELETE CASCADE,
    input_fingerprint VARCHAR(64) NOT NULL,
    state VARCHAR(16) NOT NULL CHECK (state IN ('IN_FLIGHT','COMPLETED','FAILED')),
    result JSONB,
    created_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
    PRIMARY KEY(task_id,input_fingerprint),
    CHECK ((state='COMPLETED') = (result IS NOT NULL))
);
