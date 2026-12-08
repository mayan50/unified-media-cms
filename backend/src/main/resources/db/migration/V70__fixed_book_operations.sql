ALTER TABLE pipeline_jobs ADD COLUMN book_operation jsonb;
ALTER TABLE pipeline_runs ADD COLUMN book_operation jsonb;
ALTER TABLE pipeline_jobs ADD CONSTRAINT book_operation_excludes_other_plans
    CHECK (book_operation IS NULL OR (book_request IS NULL AND graph_definition IS NULL));
ALTER TABLE pipeline_runs ADD CONSTRAINT book_operation_excludes_other_plans
    CHECK (book_operation IS NULL OR (book_plan IS NULL AND graph_definition_snapshot IS NULL AND compiled_plan_snapshot IS NULL));
