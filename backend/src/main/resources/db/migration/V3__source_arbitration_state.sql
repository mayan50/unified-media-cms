-- PLUGIN-03B 五：来源级裁决持久化状态机（显式、类型化）
-- 取代 task.manual_override 的"跳过全部 scraper"含义：
--   status PENDING  → 该来源待裁决（当前待裁决 sourceId）
--   status RESOLVED → 已人工解决（apply 后），resume 时跳过且不再重复搜索
--   status SKIPPED  → 显式跳过（单来源）
-- skip-all 不按行表达，而用 task 级显式枚举列 source_arbitration_mode = 'SKIP_ALL'
CREATE TABLE pipeline_source_arbitrations (
    id uuid NOT NULL,
    task_id uuid NOT NULL,
    run_id uuid,
    source_id varchar(64) NOT NULL,
    status varchar(16) NOT NULL,
    safe_summary varchar(500),
    created_at timestamp(6) without time zone NOT NULL,
    updated_at timestamp(6) without time zone NOT NULL,
    resolved_at timestamp(6) without time zone,
    CONSTRAINT pk_pipeline_source_arbitrations PRIMARY KEY (id),
    CONSTRAINT uk_source_arb_task_source UNIQUE (task_id, source_id),
    CONSTRAINT ck_source_arb_status CHECK (status IN ('PENDING', 'RESOLVED', 'SKIPPED'))
);

CREATE INDEX idx_source_arb_task ON pipeline_source_arbitrations (task_id);

-- 任务级来源裁决模式：NONE（默认，逐来源状态）/ SKIP_ALL（显式跳过全部来源）
ALTER TABLE pipeline_tasks ADD COLUMN source_arbitration_mode varchar(16)
    CONSTRAINT ck_task_source_arb_mode CHECK (source_arbitration_mode IN ('NONE', 'SKIP_ALL'));
UPDATE pipeline_tasks SET source_arbitration_mode = 'NONE' WHERE source_arbitration_mode IS NULL;
ALTER TABLE pipeline_tasks ALTER COLUMN source_arbitration_mode SET NOT NULL;
ALTER TABLE pipeline_tasks ALTER COLUMN source_arbitration_mode SET DEFAULT 'NONE';

-- PLUGIN-03B 五：删除 task.manual_override 的 scraper 特例含义与旧 arbitrationData 载荷列
-- （当前项目不要求兼容旧开发数据；来源级状态由 pipeline_source_arbitrations 承载）
ALTER TABLE pipeline_tasks DROP CONSTRAINT IF EXISTS ck_tasks_scrape_status_check;
ALTER TABLE pipeline_tasks DROP COLUMN IF EXISTS manual_override;
ALTER TABLE pipeline_tasks DROP COLUMN IF EXISTS arbitration_data;
