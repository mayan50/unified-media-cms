-- FIXED-01: executable graph configuration is retired, not a second runtime.
-- Approved development-data retirement: discard only obsolete graph definitions
-- and compiled plans. Keep jobs/runs/tasks/logs, works/files, fixed plans and all
-- application settings / managed secrets / storage and model connections intact.
-- A pre-upgrade database backup is required if obsolete graph configuration is
-- needed for historical investigation. No graph configuration is reconstructed.
UPDATE templates SET graph_definition='{}'::jsonb WHERE graph_definition <> '{}'::jsonb;
UPDATE pipeline_jobs SET graph_definition=NULL WHERE graph_definition IS NOT NULL;
UPDATE pipeline_runs SET graph_definition_snapshot=NULL, compiled_plan_snapshot=NULL
WHERE graph_definition_snapshot IS NOT NULL OR compiled_plan_snapshot IS NOT NULL;
