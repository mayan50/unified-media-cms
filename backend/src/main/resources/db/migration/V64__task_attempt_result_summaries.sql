-- Observations belong to a task attempt, independently of mutable work/edition metadata.
-- No backfill: older runs cannot be reconstructed from present-day works or logs.
ALTER TABLE pipeline_tasks ADD COLUMN result_snapshots jsonb;
