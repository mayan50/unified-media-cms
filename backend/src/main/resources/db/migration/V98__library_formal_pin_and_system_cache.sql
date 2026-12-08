-- V98: 资源库可重建副本改由系统缓存策略管理；正式资料位置改为逐组固定，配置变更只影响后续写入
-- （REQ-LIBRARY-01 2026-11-19 用户定案）。
--
-- 1) collection_groups 增加逐组正式位置固定列：
--    历史组的清单/封面记录在既有的位置，库级正式位置改动后必须继续从原位置读取；
--    新入库组不固定，跟随库级当前正式位置写入。三列均为兼容新增，旧行保持默认（未固定）。
ALTER TABLE collection_groups ADD COLUMN IF NOT EXISTS formal_storage_node_id UUID;
ALTER TABLE collection_groups ADD COLUMN IF NOT EXISTS formal_metadata_root TEXT;
ALTER TABLE collection_groups ADD COLUMN IF NOT EXISTS formal_location_pinned BOOLEAN NOT NULL DEFAULT FALSE;

-- 便于系统缓存回收按库定位组；正式位置固定列不做索引（只按组主键读取）。
CREATE INDEX IF NOT EXISTS idx_collection_groups_library_sync
    ON collection_groups (library_id, sync_state);
