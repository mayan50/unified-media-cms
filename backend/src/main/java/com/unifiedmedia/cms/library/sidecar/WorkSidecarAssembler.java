package com.unifiedmedia.cms.library.sidecar;

import com.unifiedmedia.cms.entity.Asset;
import com.unifiedmedia.cms.entity.AssetContentVersion;
import com.unifiedmedia.cms.entity.AssetFile;
import com.unifiedmedia.cms.entity.BookDetail;

import java.util.List;
import java.util.Map;

/**
 * 按媒体类型装配三层伴生元数据（work.json / <文件名>.json）的策略接口。
 * 以后新增漫画、影视、有声书、音乐等媒体类型时，只需注册对应 {@code @Component} 实现，
 * 无需修改通用写入与同步服务。
 */
public interface WorkSidecarAssembler {

    boolean supports(String mediaType);

    /** 装配作品根 work.json（仅作品共享资料，封面路径相对当前目录）。 */
    WorkSidecar assembleWork(WorkContext context);

    /** 装配单个媒体文件的 <文件名>.json（仅文件校验、版本、分卷坐标与伴生文件）。 */
    ItemSidecar assembleItem(ItemContext context);

    record WorkContext(
            String mediaType,
            Asset asset,
            AssetContentVersion version,
            BookDetail detail,
            Map<String, Object> adoptedMetadata,
            String coverFileName,
            String coverSha256) {}

    record ItemContext(
            AssetFile mediaFile,
            AssetContentVersion version,
            String edition,
            SidecarModels.Coordinate group,
            SidecarModels.Coordinate part,
            List<SidecarModels.CompanionRef> companions) {}
}
