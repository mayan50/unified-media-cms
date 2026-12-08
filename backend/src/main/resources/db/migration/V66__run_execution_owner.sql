-- Worker ownership is distinct from business state (including cancellation/finalization).
ALTER TABLE pipeline_runs ADD COLUMN execution_owner uuid;
