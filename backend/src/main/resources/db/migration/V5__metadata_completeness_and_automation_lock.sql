-- PLUGIN-03C 三/四：元数据完整性裁决表 + 资产自动化全本锁
-- 推荐重建开发数据库（项目当前不要求兼容旧业务数据）。

-- 3.3 缺失字段裁决（类型化状态机；乐观锁 row_version）
CREATE TABLE pipeline_metadata_decisions (
    id uuid NOT NULL,
    task_id uuid NOT NULL,
    run_id uuid NOT NULL,
    status varchar(16) NOT NULL,
    missing_fields_json jsonb NOT NULL,
    supplied_values_json jsonb,
    row_version bigint NOT NULL DEFAULT 0,
    created_at timestamp(6) without time zone NOT NULL,
    updated_at timestamp(6) without time zone NOT NULL,
    resolved_at timestamp(6) without time zone,
    CONSTRAINT pk_pipeline_metadata_decisions PRIMARY KEY (id),
    CONSTRAINT uk_metadata_decision_task UNIQUE (task_id),
    CONSTRAINT ck_metadata_decision_status CHECK (status IN ('PENDING', 'RESOLVED', 'WAIVED')),
    CONSTRAINT fk_metadata_decision_task FOREIGN KEY (task_id)
        REFERENCES pipeline_tasks (id) ON DELETE CASCADE,
    CONSTRAINT fk_metadata_decision_run FOREIGN KEY (run_id)
        REFERENCES pipeline_runs (id) ON DELETE CASCADE
);

CREATE INDEX idx_metadata_decision_run ON pipeline_metadata_decisions (run_id);

-- 4.2 全本自动化锁：开启后所有自动元数据更新（含自动封面替换）被阻止；人工不受限
ALTER TABLE assets ADD COLUMN automation_locked boolean;
UPDATE assets SET automation_locked = FALSE WHERE automation_locked IS NULL;
ALTER TABLE assets ALTER COLUMN automation_locked SET NOT NULL;
ALTER TABLE assets ALTER COLUMN automation_locked SET DEFAULT FALSE;
