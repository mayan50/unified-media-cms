-- PLUGIN-03A: node failure policy + bounded auto-retry bookkeeping.
-- Every real execution attempt records the resolved failure mode and its try position
-- (1..limit, inclusive of the first execution). Retried attempts append new rows with
-- an incremented node_attempt_no; a previous FAILED row is never overwritten.

ALTER TABLE public.pipeline_task_node_logs
    ADD COLUMN failure_mode character varying(20) NOT NULL DEFAULT 'REQUIRED';

ALTER TABLE public.pipeline_task_node_logs
    ADD COLUMN execution_try_no integer NOT NULL DEFAULT 1;

ALTER TABLE public.pipeline_task_node_logs
    ADD COLUMN execution_try_limit integer NOT NULL DEFAULT 1;

ALTER TABLE public.pipeline_task_node_logs
    ADD CONSTRAINT pipeline_task_node_logs_failure_mode_check
    CHECK (failure_mode IN ('REQUIRED', 'BEST_EFFORT'));

ALTER TABLE public.pipeline_task_node_logs
    ADD CONSTRAINT pipeline_task_node_logs_execution_try_no_check
    CHECK (execution_try_no >= 1);

ALTER TABLE public.pipeline_task_node_logs
    ADD CONSTRAINT pipeline_task_node_logs_execution_try_limit_check
    CHECK (execution_try_limit BETWEEN 1 AND 3);

-- PLUGIN-03A.1 六：交叉约束 —— 尝试序号不得超过总上限
ALTER TABLE public.pipeline_task_node_logs
    ADD CONSTRAINT pipeline_task_node_logs_execution_try_cross_check
    CHECK (execution_try_no <= execution_try_limit);

-- PLUGIN-03A：Run 聚合新增 WARN 终态（BEST_EFFORT 降级 / 部分保存降级，非错误完成）
ALTER TABLE public.pipeline_runs DROP CONSTRAINT pipeline_runs_status_check;
ALTER TABLE public.pipeline_runs
    ADD CONSTRAINT pipeline_runs_status_check
    CHECK (status IN ('QUEUED', 'RUNNING', 'CANCELLING', 'SUCCESS', 'WARN', 'FAILED',
                      'PENDING_ARBITRATION', 'SKIPPED', 'CANCELLED'));
