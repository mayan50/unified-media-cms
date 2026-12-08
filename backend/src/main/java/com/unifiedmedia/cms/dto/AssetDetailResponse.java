package com.unifiedmedia.cms.dto;

import com.fasterxml.jackson.databind.annotation.JsonSerialize;
import com.unifiedmedia.cms.config.VfsUriSerializer;
import com.unifiedmedia.cms.entity.Asset;
import com.unifiedmedia.cms.entity.BookDetail;
import com.unifiedmedia.cms.entity.MediaReview;
import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.List;
import java.util.Map;
import java.util.UUID;

@Data
@NoArgsConstructor
@AllArgsConstructor
public class AssetDetailResponse {
    private UUID contentVersionId;
    private Long contentVersionRevision;
    private Asset asset;
    private List<FileDetailDTO> files;
    private BookDetail bookDetail;
    private List<CreatorEntry> creators;
    private List<TagEntry> tags;
    private List<CategoryEntry> categories;
    private List<ExternalIdEntry> externalIds;
    private List<TrackEntry> mediaTracks;
    private List<MediaReview> mediaReviews;
    private List<AssetAttachmentDTO> attachments;

    @JsonSerialize(using = VfsUriSerializer.class)
    private String coverProxyUrl;
    /** Selected-version display; the asset response is a detached editor projection. */
    private String effectiveTitle;
    private String effectiveSummary;
    /** ER-2/ER-3/ER-4: 展示投影与可编辑拥有者资料分离——display／effective 字段为统一展示补接结果。 */
    private Integer effectivePublishYear;
    /** creators/tags/categories 始终是拥有者（资产/工作/版本）自己的可编辑资料。 */
    private List<CreatorEntry> displayCreators;
    private List<TagEntry> displayTags;
    private List<CategoryEntry> displayCategories;
    /**
     * RF-2/RF-4：展示来源状态——仅统一读取（无显式 versionId）时返回。
     * 键为展示字段（title/summary/author/tags/categories/publishYear/cover），值为决定该字段
     * 落位的收藏组 id。字段出现在此映射＝组已对该字段表态（有效值或明确清除，effective/display
     * 即最终展示值，前端不再回退拥有者旧值）；键不存在＝组未提供，展示按拥有者链回退。
     * 拥有者编辑入口据此提示"页面展示值来自整理资料"，并可链接到对应收藏组。
     */
    private Map<String, String> displaySources;

    /** View keys identify chapter rows; version chapters need no invented persisted MediaTrack. */
    public record TrackEntry(String id, UUID assetId, Integer trackIndex, String title,
            Integer lineNumber, Long startTimeMs, Long durationMs, Long streamSize) {}

    @Data @NoArgsConstructor @AllArgsConstructor
    public static class FileDetailDTO {
        private UUID id;
        private String fileName;
        private String remotePath;
        private Long fileSize;
        private String mimeType;
        private String mediaFormat;
        private String mediaCategory;
        private Map<String, Object> mediaDetails;
        private String contentHash;
        private StorageNodeBriefDTO storageNode;
        private UUID contentVersionId;
        private String publicationPurpose;
        public FileDetailDTO(UUID id,String fileName,String remotePath,Long fileSize,String mimeType,String mediaFormat,
                String mediaCategory,Map<String,Object> mediaDetails,String contentHash,StorageNodeBriefDTO storageNode) {
            this(id,fileName,remotePath,fileSize,mimeType,mediaFormat,mediaCategory,mediaDetails,contentHash,storageNode,null,null);
        }
    }

    @Data @NoArgsConstructor @AllArgsConstructor
    public static class StorageNodeBriefDTO {
        private UUID id;
        private String name;
        private String providerType;
    }

    @Data @NoArgsConstructor @AllArgsConstructor
    public static class CreatorEntry {
        private String id;
        private String name;
        private String role;
    }

    @Data @NoArgsConstructor @AllArgsConstructor
    public static class TagEntry {
        private String id;
        private String name;
    }

    @Data @NoArgsConstructor @AllArgsConstructor
    public static class CategoryEntry {
        private String id;
        private String name;
        private String mediaType;
    }

    @Data @NoArgsConstructor @AllArgsConstructor
    public static class ExternalIdEntry {
        private String id;
        private String source;
        private String identifier;
        private String url;
    }
}
