CREATE TABLE ai_plugin_model_bindings (
    plugin_id VARCHAR(80) NOT NULL,
    node_type VARCHAR(250) NOT NULL,
    field_key VARCHAR(80) NOT NULL,
    model_id UUID NOT NULL REFERENCES ai_models(id),
    PRIMARY KEY(plugin_id,node_type,field_key)
);
CREATE TABLE pipeline_ai_metadata (
    task_id UUID NOT NULL REFERENCES pipeline_tasks(id) ON DELETE CASCADE,
    consumer VARCHAR(80) NOT NULL,
    input_hash VARCHAR(64) NOT NULL,
    request_fingerprint VARCHAR(64) NOT NULL,
    state VARCHAR(16) NOT NULL CHECK(state IN ('IN_FLIGHT','COMPLETED','FAILED')),
    result JSONB,
    created_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
    PRIMARY KEY(task_id,consumer,input_hash),
    CHECK((state='COMPLETED')=(result IS NOT NULL))
);
