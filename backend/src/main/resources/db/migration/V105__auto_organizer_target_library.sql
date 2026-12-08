-- E01（2026-12-01 用户确认）：自动整理规则支持显式选定目标资源库（复制归档，保留原目录文件）；
-- 既有规则保持 target_library_id = NULL，继续沿用当前系统资源位置并保留原件。
ALTER TABLE organizer_directory_watches
    ADD COLUMN IF NOT EXISTS target_library_id UUID REFERENCES media_libraries(id) ON DELETE SET NULL;
