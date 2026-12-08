ALTER TABLE pipeline_tasks ADD COLUMN organization_outcome jsonb;
COMMENT ON COLUMN pipeline_tasks.organization_outcome IS 'Fixed workflow receipts; never inferred from legacy node logs';
