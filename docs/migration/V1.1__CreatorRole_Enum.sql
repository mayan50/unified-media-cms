-- ============================================================
-- V1.1: 创作者角色从中文字符串迁移为英文枚举值
-- 执行顺序：必须在此代码部署之前执行
-- ============================================================

-- 创作者角色数据清洗
-- 注意：需要先处理 NULL 值，否则与 '作者' 同时变为 'AUTHOR' 时可能违反唯一约束
-- Step 1: 将 NULL 角色设为 '作者'（如果同一 asset+creator 已有 '作者' 角色则删除 NULL 行）
DELETE FROM asset_creators
WHERE role IS NULL
  AND EXISTS (
    SELECT 1 FROM asset_creators ac2
    WHERE ac2.asset_id = asset_creators.asset_id
      AND ac2.creator_id = asset_creators.creator_id
      AND ac2.role = '作者'
  );

UPDATE asset_creators SET role = '作者' WHERE role IS NULL;

-- Step 2: 去重 — 同一 asset+creator+角色 可能有多行（数据异常），保留 id 最大的
-- 注意：PostgreSQL 的 UUID 类型不支持 MAX()，使用 DISTINCT ON 替代
DELETE FROM asset_creators
WHERE id NOT IN (
    SELECT DISTINCT ON (asset_id, creator_id, role) id
    FROM asset_creators
    ORDER BY asset_id, creator_id, role, id DESC
);

-- Step 3: 中文 → 英文枚举值
UPDATE asset_creators SET role = 'AUTHOR' WHERE role = '作者';
UPDATE asset_creators SET role = 'TRANSLATOR' WHERE role = '译者';
UPDATE asset_creators SET role = 'ILLUSTRATOR' WHERE role = '插画师';
UPDATE asset_creators SET role = 'EDITOR' WHERE role = '编者';

-- Step 4: Schema 调整
-- 注意：如果 JPA ddl-auto=update，Hibernate 会自动处理
-- 手动执行时需要：
-- ALTER TABLE asset_creators ALTER COLUMN role SET NOT NULL;
-- ALTER TABLE asset_creators ALTER COLUMN role TYPE varchar(32);
