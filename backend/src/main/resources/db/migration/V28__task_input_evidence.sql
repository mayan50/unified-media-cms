-- A changed input is a new organization input, not an update of the old edition.
ALTER TABLE pipeline_tasks ADD COLUMN input_content_hash varchar(64);
ALTER TABLE pipeline_tasks ADD COLUMN input_history jsonb;
ALTER TABLE pipeline_tasks ADD CONSTRAINT ck_task_input_hash
    CHECK (input_content_hash IS NULL OR input_content_hash ~ '^[0-9a-f]{64}$');
ALTER TABLE pipeline_tasks ADD CONSTRAINT ck_task_input_history
    CHECK (input_history IS NULL OR jsonb_typeof(input_history) = 'array');
UPDATE pipeline_tasks t SET input_content_hash=v.registration_identity->>'rawHash'
    FROM asset_content_versions v WHERE t.content_version_id=v.id;

-- Keep previous decisions for diagnostics; only the current input may control execution.
ALTER TABLE pipeline_source_arbitrations ADD COLUMN input_retired boolean NOT NULL DEFAULT false;
ALTER TABLE pipeline_metadata_decisions ADD COLUMN input_retired boolean NOT NULL DEFAULT false;
ALTER TABLE pipeline_asset_decisions ADD COLUMN input_retired boolean NOT NULL DEFAULT false;
ALTER TABLE pipeline_source_arbitrations DROP CONSTRAINT uk_source_arb_task_source;
ALTER TABLE pipeline_metadata_decisions DROP CONSTRAINT uk_metadata_decision_task;
ALTER TABLE pipeline_asset_decisions DROP CONSTRAINT ux_asset_decision;
CREATE UNIQUE INDEX uk_source_arb_task_source ON pipeline_source_arbitrations(task_id,source_id) WHERE NOT input_retired;
CREATE UNIQUE INDEX uk_metadata_decision_task ON pipeline_metadata_decisions(task_id) WHERE NOT input_retired;
CREATE UNIQUE INDEX ux_asset_decision ON pipeline_asset_decisions(task_id,decision_id) WHERE NOT input_retired;
