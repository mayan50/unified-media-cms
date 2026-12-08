-- V89: 资源库包A返工 —— 资料安全收口、显式跨库范围、可取消/可恢复扫描。
-- 1) 扫描分项允许 CANCELLED（中途取消的权威落账，不再只有作业级 CANCELLED）。
ALTER TABLE library_scan_items DROP CONSTRAINT lsi_state_check;
ALTER TABLE library_scan_items ADD CONSTRAINT lsi_state_check
    CHECK (state IN ('PENDING','PROCESSED','SKIPPED_UNCHANGED','FAILED','CANCELLED'));

-- 2) 扫描作业的库范围与跨库来源留证：普通库内任务 vs 显式跨库整理。
ALTER TABLE library_scan_jobs ADD COLUMN scope_mode character varying(16) NOT NULL DEFAULT 'LIBRARY';
ALTER TABLE library_scan_jobs ADD COLUMN source_library_id uuid REFERENCES media_libraries(id);
ALTER TABLE library_scan_jobs ADD COLUMN target_library_id uuid REFERENCES media_libraries(id);
ALTER TABLE library_scan_jobs ADD COLUMN cancel_requested_at timestamp(6);
ALTER TABLE library_scan_jobs ADD CONSTRAINT lsj_scope_check CHECK (scope_mode IN ('LIBRARY','CROSS_LIBRARY'));

-- 恢复器按状态捞取非终态作业；取消时间点用于审计。
CREATE INDEX idx_lsj_status ON library_scan_jobs(status);
CREATE INDEX idx_lsj_scope ON library_scan_jobs(scope_mode);
