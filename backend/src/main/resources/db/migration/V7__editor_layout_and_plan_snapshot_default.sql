-- GRAPH-01B.1：编辑器画布布局持久化 + 快照默认值收口
-- 1. templates 新增 editor_layout：仅存节点 ID → 有限数字坐标（画布布局），供编辑器恢复视图。
--    不属于 GraphDefinitionV2、不进执行计划、不存配置/密钥；缺失或非法时由应用层回退默认排列。
ALTER TABLE templates ADD COLUMN editor_layout jsonb;

-- 2. 移除 compiled_plan_snapshot 的无效 '{}' 默认值（V6 引入；快照必须来自真实编译，
--    空对象不是合法计划 —— 默认值只会掩盖缺失，改为显式 NOT NULL 无默认）。
ALTER TABLE pipeline_runs ALTER COLUMN compiled_plan_snapshot DROP DEFAULT;
