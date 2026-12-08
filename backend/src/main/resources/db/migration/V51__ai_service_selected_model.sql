ALTER TABLE ai_service_connections ADD COLUMN selected_model_key varchar(250);
UPDATE ai_service_connections s SET selected_model_key=(
    SELECT m.model_key FROM ai_models m WHERE m.service_id=s.id ORDER BY m.name,m.model_key LIMIT 1
);
