-- Only normalized evidence and a request hash, never API keys or raw queries.
CREATE TABLE pipeline_plugin_search_calls (
 task_id UUID NOT NULL REFERENCES pipeline_tasks(id) ON DELETE CASCADE,
 consumer VARCHAR(80) NOT NULL,
 input_hash VARCHAR(64) NOT NULL,
 execution_key VARCHAR(80) NOT NULL,
 request_fingerprint VARCHAR(64) NOT NULL,
 state VARCHAR(16) NOT NULL CHECK(state IN ('IN_FLIGHT','COMPLETED','FAILED')),
 result JSONB,
 PRIMARY KEY(task_id,consumer,input_hash,execution_key)
);
