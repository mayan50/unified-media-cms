-- LIBRARY-01 第一大阶段（docs/plans/MULTI-STORAGE-LIBRARY-DESIGN.md 2026-11-12）：
-- 资源库扫描/整理作业接回原任务承载（PipelineJob/Run/Task）。
-- 1) pipeline_jobs / pipeline_runs 新增库扫描请求（提交时冻结、Run 快照不可变），
--    不复用 book_request 语义；2) library_scan_jobs 记录承载它的原任务 Job/Run——
--    新作业由原任务体系调度，旧体系只保留历史与遗留中断恢复；不改既有列与数据。
ALTER TABLE pipeline_jobs ADD COLUMN IF NOT EXISTS library_scan_request jsonb;
ALTER TABLE pipeline_runs ADD COLUMN IF NOT EXISTS library_scan_request_snapshot jsonb;
ALTER TABLE library_scan_jobs ADD COLUMN IF NOT EXISTS pipeline_job_id uuid;
ALTER TABLE library_scan_jobs ADD COLUMN IF NOT EXISTS pipeline_run_id uuid;
