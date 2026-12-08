package com.unifiedmedia.cms.library.dto;

import java.util.List;
import java.util.Map;
import java.util.UUID;

/** 资源库首包 A 的只读视图对象；不直接暴露实体引用，避免前端依赖表结构。 */
public final class LibraryViews {

    private LibraryViews() {}

    /** 资源库只读视图（返工 S4）：控制器不再直接返回 JPA 实体，字段名与前端契约保持一致。
     *  displayOrder 为持久化优先级（2026-11-17 起为唯一预选依据）；isDefault 为已撤下概念的遗留兼容字段，
     *  正常数据恒为 false，保留在末尾不动以维持旧构造器与前端契约兼容。 */
    /** contentDisplayPath（2026-11-21 存库定案）：内容目录的可读路径（云端面包屑名链），存于 media_library_directories.display_name；
     *  历史行 display_name 存的是库名（非路径形态），服务层回 null、前端走现场解析回填，不让库名冒充路径。 */
    public record LibraryView(UUID id, String name, List<String> allowedMediaTypes,
                              Map<String, Object> settings, String metadataRetention,
                              UUID formalMetadataNodeId, String formalMetadataRoot,
                              String localMetadataRoot, String createdAt, String updatedAt,
                              UUID contentDirectoryId, UUID contentStorageNodeId, String contentRoot,
                              String contentDisplayPath,
                              int displayOrder, boolean isDefault,
                              int workCount, Map<String, Integer> typeCounts,
                              UUID activeScanJobId, UUID activeScanRunId) {
        public LibraryView(UUID id, String name, List<String> allowedMediaTypes, Map<String, Object> settings,
                           String metadataRetention, UUID formalMetadataNodeId, String formalMetadataRoot,
                           String localMetadataRoot, String createdAt, String updatedAt,
                           UUID contentDirectoryId, UUID contentStorageNodeId, String contentRoot,
                           String contentDisplayPath, int displayOrder, boolean isDefault) {
            this(id, name, allowedMediaTypes, settings, metadataRetention, formalMetadataNodeId, formalMetadataRoot,
                    localMetadataRoot, createdAt, updatedAt, contentDirectoryId, contentStorageNodeId, contentRoot,
                    contentDisplayPath, displayOrder, isDefault, 0, Map.of(), null, null);
        }

        public LibraryView(UUID id, String name, List<String> allowedMediaTypes, Map<String,Object> settings,
                           String metadataRetention, UUID formalMetadataNodeId, String formalMetadataRoot,
                           String localMetadataRoot, String createdAt, String updatedAt,
                           UUID contentDirectoryId, UUID contentStorageNodeId, String contentRoot) {
            this(id,name,allowedMediaTypes,settings,metadataRetention,formalMetadataNodeId,formalMetadataRoot,
                    localMetadataRoot,createdAt,updatedAt,contentDirectoryId,contentStorageNodeId,contentRoot,null,0,false,
                    0,Map.of(),null,null);
        }

        public LibraryView(UUID id, String name, List<String> allowedMediaTypes, Map<String,Object> settings,
                           String metadataRetention, UUID formalMetadataNodeId, String formalMetadataRoot,
                           String localMetadataRoot, String createdAt, String updatedAt) {
            this(id,name,allowedMediaTypes,settings,metadataRetention,formalMetadataNodeId,formalMetadataRoot,
                    localMetadataRoot,createdAt,updatedAt,null,null,null,null,0,false,
                    0,Map.of(),null,null);
        }
    }

    /** 库目录只读视图；目录归属库在视图中显式可见，跨库请求在服务层即被拒绝。 */
    public record DirectoryView(UUID id, UUID libraryId, UUID storageNodeId, String rootPath,
                                String role, String displayName, String createdAt) {}

    /**
     * 新建库的服务器侧本地资料根建议（U4）：基于部署配置的受控基目录生成每库唯一子目录，
     * 纯只读建议、不产生磁盘副作用；真正的隔离/权限/建目录仍由创建接口的既有硬校验负责。
     */
    public record DefaultLocalRootView(UUID storageNodeId, String path, String baseRoot) {}

    /**
     * 版本组卡片/列表浏览摘要：作者与封面存在性直接取自库内已采用资料（DB 单行读取，
     * 不触发每卡一次详情请求或原始文件下载）；libraryName 供全部库聚合浏览标注归属。
     */
    public record GroupSummary(UUID id, UUID libraryId, UUID assetId, String title, String workKey,
                               String groupKey, String mediaType, String organizationMode,
                               String syncState, String status, int entryCount, int fileCount,
                               int revision, Map<String, Object> versionTraits,
                               String libraryName, String author, boolean hasCover) {}

    public record FileView(UUID collectionFileId, UUID assetFileId, UUID entryId, String fileName,
                           String storageName, String remotePath, String mediaFormat, String mimeType,
                           String role, int position, String contentSha256, Long fileSize,
                           String resourceState, String coverageNote,
                           // 返工 R6：收藏文件必须给出可核验的打开/下载入口；不可达时明确状态，不造假链接。
                           String vfsUri, String openUrl, boolean contentAccessible, String accessState,
                           Map<String,Object> supplement) {}

    public record EntryView(UUID id, String sourceKey, String displayName, int position,
                            Map<String, Object> coverage, Map<String, Object> traits,
                            Map<String, Object> publicationMetadata, List<String> lockedFields,
                            List<FileView> files) {}

    public record GroupDetail(UUID id, UUID libraryId, String libraryName, UUID assetId, String title,
                              String workKey, String groupKey, String mediaType, String organizationMode,
                              String syncState, String status, int revision, String formalLocator,
                              String manifestSha256, String lastSyncError, boolean cachePresent,
                              Map<String, Object> versionTraits, Map<String, Object> sourceSnapshot,
                              Map<String, Object> adoptedMetadata, List<String> lockedFields,
                              boolean automationLocked, List<EntryView> entries, List<FileView> looseFiles,
                              // 返工 R7：详情必须真实回读资料位置并报告来源，不能只看缓存存在性、其余全信数据库。
                              String metadataReadSource, String manifestReadSha256,
                              boolean manifestReadMatchesDb) {}

}
