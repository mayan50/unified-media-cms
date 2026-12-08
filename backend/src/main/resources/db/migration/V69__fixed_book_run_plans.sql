ALTER TABLE pipeline_jobs ADD COLUMN book_request jsonb;
ALTER TABLE pipeline_runs ADD COLUMN book_plan jsonb;
ALTER TABLE pipeline_jobs ALTER COLUMN graph_definition DROP NOT NULL;
ALTER TABLE pipeline_runs ALTER COLUMN graph_definition_snapshot DROP NOT NULL;
ALTER TABLE pipeline_runs ALTER COLUMN compiled_plan_snapshot DROP NOT NULL;
ALTER TABLE pipeline_jobs ADD CONSTRAINT book_request_excludes_graph
    CHECK (book_request IS NULL OR graph_definition IS NULL);
ALTER TABLE pipeline_runs ADD CONSTRAINT book_plan_excludes_graph
    CHECK (book_plan IS NULL OR (graph_definition_snapshot IS NULL AND compiled_plan_snapshot IS NULL));
