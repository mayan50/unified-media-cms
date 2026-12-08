-- PLUGIN-03B.1 三.6：来源裁决表真实数据库约束（不改写 V1/V2/V3）
-- 外键 + 明确级联策略：Task 删除 → 来源裁决行级联删除；Run 删除 → 同样级联
-- （来源裁决状态是 Task 的执行期附属状态，不独立存在）。
ALTER TABLE pipeline_source_arbitrations
    ADD CONSTRAINT fk_source_arb_task FOREIGN KEY (task_id)
    REFERENCES pipeline_tasks (id) ON DELETE CASCADE;

ALTER TABLE pipeline_source_arbitrations
    ADD CONSTRAINT fk_source_arb_run FOREIGN KEY (run_id)
    REFERENCES pipeline_runs (id) ON DELETE CASCADE;
