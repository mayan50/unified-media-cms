-- Preserve configured services, models, bindings and credential references.
UPDATE ai_service_connections
SET protocol='openai', base_url=rtrim(base_url,'/') || '/v1', revision=revision+1
WHERE protocol='ollama';
ALTER TABLE ai_service_connections DROP CONSTRAINT ai_service_connections_protocol_check;
ALTER TABLE ai_service_connections ADD CHECK (protocol='openai');
ALTER TABLE ai_models ADD COLUMN context_window integer CHECK (context_window > 0);
-- An omitted display name uses the full model ID (up to 250 characters).
ALTER TABLE ai_models ALTER COLUMN name TYPE varchar(250);
ALTER TABLE ai_models ADD COLUMN max_output_tokens integer CHECK (max_output_tokens > 0);
ALTER TABLE ai_models ADD COLUMN capabilities jsonb NOT NULL DEFAULT '[]';
ALTER TABLE ai_models ADD COLUMN reasoning_effort varchar(16) NOT NULL DEFAULT 'auto'
    CHECK (reasoning_effort IN ('auto','none','low','medium','high'));
UPDATE ai_models SET capabilities='["thinking"]'::jsonb,
    reasoning_effort=CASE WHEN thinking='off' THEN 'none' ELSE 'auto' END
WHERE thinking IN ('on','off');
ALTER TABLE ai_models ADD CHECK (context_window IS NULL OR max_output_tokens IS NULL OR max_output_tokens <= context_window);
-- Native Ollama boolean controls are not a universal OpenAI request parameter.
ALTER TABLE ai_models DROP COLUMN thinking;
