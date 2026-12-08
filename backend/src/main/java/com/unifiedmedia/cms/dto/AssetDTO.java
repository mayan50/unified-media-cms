package com.unifiedmedia.cms.dto;

import com.unifiedmedia.cms.entity.Asset;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.time.LocalDateTime;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

/**
 * Asset 列表/单条查询的 DTO — 避免直接暴露 JPA Entity。
 * 序列化时不会触发懒加载关联，也不会泄露内部字段。
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class AssetDTO {
    private UUID id;
    private LocalDateTime createdAt;
    private LocalDateTime updatedAt;
    private String title;
    private String readingStatus;
    private String mediaType;
    private Integer publishYear;
    private String coverUrl;
    private String originalTitle;
    private java.util.List<String> aliases;
    private String tagline;
    private String summary;
    private Set<String> tagNames;
    private Set<String> categoryNames;
    private Set<String> lockedFields;

    public static AssetDTO fromEntity(Asset asset) {
        return AssetDTO.builder()
                .id(asset.getId())
                .createdAt(asset.getCreatedAt())
                .updatedAt(asset.getUpdatedAt())
                .title(asset.getTitle())
                .readingStatus(asset.getReadingStatus())
                .mediaType(asset.getMediaType())
                .publishYear(asset.getPublishYear())
                .coverUrl(asset.getCoverUrl())
                .originalTitle(asset.getOriginalTitle()).aliases(asset.getAliases())
                .tagline(asset.getTagline())
                .summary(asset.getSummary())
                .tagNames(asset.getTags() != null
                        ? asset.getTags().stream().map(Tag -> Tag.getName()).collect(Collectors.toSet())
                        : Set.of())
                .categoryNames(asset.getCategories() != null
                        ? asset.getCategories().stream().map(Cat -> Cat.getName()).collect(Collectors.toSet())
                        : Set.of())
                .lockedFields(asset.getLockedFields())
                .build();
    }
}
