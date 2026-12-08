package com.unifiedmedia.cms.pipeline.core;

import lombok.Getter;
import lombok.RequiredArgsConstructor;

/**
 * 文件发布的数据库关联目标，由业务发布方选择明确的写入器。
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
