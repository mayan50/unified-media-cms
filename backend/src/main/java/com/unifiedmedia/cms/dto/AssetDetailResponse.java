package com.unifiedmedia.cms.dto;

import com.fasterxml.jackson.databind.annotation.JsonSerialize;
import com.unifiedmedia.cms.config.VfsUriSerializer;
import com.unifiedmedia.cms.entity.Asset;
import com.unifiedmedia.cms.entity.BookDetail;
import com.unifiedmedia.cms.entity.MediaReview;
import com.unifiedmedia.cms.entity.MediaTrack;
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
    private Asset asset;
    private List<FileDetailDTO> files;
    private BookDetail bookDetail;
    private List<CreatorEntry> creators;
    private List<TagEntry> tags;
    private List<CategoryEntry> categories;
    private List<ExternalIdEntry> externalIds;
    private List<MediaTrack> mediaTracks;
    private List<MediaReview> mediaReviews;
    private List<AssetAttachmentDTO> attachments;

    @JsonSerialize(using = VfsUriSerializer.class)
    private String coverProxyUrl;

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