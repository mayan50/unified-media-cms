-- GRAPH-01B：Graph V2 生产切换（不兼容 V1，不迁移）
-- 旧库若存在工作流数据（templates/jobs/runs 任一非空），本迁移以固定安全消息失败，
-- 提示开发者重建开发数据库。程序绝不静默删除用户媒体/Asset/StorageNode/密钥。

-- 1. 旧数据存在性检查（任一非空即失败；消息固定，不含数据内容）
DO $$
DECLARE
    template_count bigint;
    job_count bigint;
    run_count bigint;
BEGIN
    SELECT COUNT(*) INTO template_count FROM templates;
    SELECT COUNT(*) INTO job_count FROM pipeline_jobs;
    SELECT COUNT(*) INTO run_count FROM pipeline_runs;
    IF template_count > 0 OR job_count > 0 OR run_count > 0 THEN
        RAISE EXCEPTION 'GRAPH-01B: 旧 Graph V1 工作流数据仍存在 (templates=%, jobs=%, runs=%)，不兼容 V1 不提供迁移；请重建开发数据库后重试',
            template_count, job_count, run_count
            USING ERRCODE = 'P0001';
    END IF;
END $$;

-- 2. templates.graph_payload → graph_definition
ALTER TABLE templates RENAME COLUMN graph_payload TO graph_definition;
ALTER TABLE templates ALTER COLUMN graph_definition SET NOT NULL;

-- 3. pipeline_jobs.execution_graph → graph_definition
ALTER TABLE pipeline_jobs RENAME COLUMN execution_graph TO graph_definition;
ALTER TABLE pipeline_jobs ALTER COLUMN graph_definition SET NOT NULL;

-- 4. pipeline_runs.execution_graph_snapshot → graph_definition_snapshot
ALTER TABLE pipeline_runs RENAME COLUMN execution_graph_snapshot TO graph_definition_snapshot;
ALTER TABLE pipeline_runs ALTER COLUMN graph_definition_snapshot SET NOT NULL;

-- 5. pipeline_runs 新增编译计划快照（Run 唯一执行依据）
ALTER TABLE pipeline_runs ADD COLUMN compiled_plan_snapshot jsonb;
ALTER TABLE pipeline_runs ALTER COLUMN compiled_plan_snapshot SET NOT NULL;
ALTER TABLE pipeline_runs ALTER COLUMN compiled_plan_snapshot SET DEFAULT '{}'::jsonb;
