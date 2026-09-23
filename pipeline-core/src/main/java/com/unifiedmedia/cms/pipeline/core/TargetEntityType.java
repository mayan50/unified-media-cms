package com.unifiedmedia.cms.pipeline.core;

import lombok.Getter;
import lombok.RequiredArgsConstructor;

/**
 * 数据库写入目标指示器 — VfsDbHandler 的路由依据。
 */
@Getter
@RequiredArgsConstructor
public enum TargetEntityType {

    ASSET_FILE("主文件", "asset_files"),
    ASSET_ATTACHMENT("附件", "asset_attachments"),
    CREATOR_PROFILE("创作者资料", "creators"),
    NO_DB_REQUIRED("无需写库", null);

    private final String label;
    /** 目标数据库表名，NO_DB_REQUIRED 为 null */
    private final String targetTable;
}
