-- V97: 默认资源库与持久化排列顺序（REQ-LIBRARY-01 2026-11-16 用户定案）。
-- 顺序与默认标记是服务端持久状态：刷新页面、重启服务后保留，不放进 settings jsonb，
-- 以便直接有序查询，并用部分唯一索引保证全库至多一个默认库。
ALTER TABLE media_libraries ADD COLUMN display_order integer;
ALTER TABLE media_libraries ADD COLUMN is_default boolean NOT NULL DEFAULT false;

-- 既有库按创建时间、名称、ID 回填从 0 开始的连续序号；created_at 为空时排最后，顺序仍确定。
WITH ordered AS (
    SELECT id, ROW_NUMBER() OVER (ORDER BY created_at NULLS LAST, name, id) - 1 AS rn
    FROM media_libraries
)
UPDATE media_libraries ml SET display_order = ordered.rn
FROM ordered
WHERE ml.id = ordered.id;

-- 服务层始终显式写入序号；DEFAULT 0 仅作为裸 SQL/旧构造路径的兜底，避免 NOT NULL 直接炸库。
ALTER TABLE media_libraries ALTER COLUMN display_order SET DEFAULT 0;
ALTER TABLE media_libraries ALTER COLUMN display_order SET NOT NULL;

-- 仅默认库进入索引：全库无默认时索引为空，有默认时唯一约束拒绝第二个。
CREATE UNIQUE INDEX ux_media_libraries_single_default
    ON media_libraries (is_default) WHERE is_default;
CREATE INDEX idx_media_libraries_display_order
    ON media_libraries (display_order);
