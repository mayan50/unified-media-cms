package com.unifiedmedia.cms.service;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.unifiedmedia.cms.dto.AssetDetailResponse;
import com.unifiedmedia.cms.dto.AssetDetailResponse.*;
import com.unifiedmedia.cms.dto.AssetAttachmentDTO;
import com.unifiedmedia.cms.dto.AssetRecommendation;
import com.unifiedmedia.cms.dto.AssetSummaryDTO;
import com.unifiedmedia.cms.dto.AssetUpdateFullRequest;
import com.unifiedmedia.cms.dto.AssetUpdateResponse;
import com.unifiedmedia.cms.entity.*;
import com.unifiedmedia.cms.pipeline.core.CreatorRole;
import com.unifiedmedia.cms.repository.*;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.LocalDate;
import java.util.*;
import java.util.stream.Collectors;

@Slf4j
@Service
@RequiredArgsConstructor
public class AssetService {

    private final AssetRepository assetRepository;
    private final AssetFileRepository assetFileRepository;
    private final StorageNodeRepository storageNodeRepository;
    private final BookDetailRepository bookDetailRepository;
    private final TagRepository tagRepository;
    private final CategoryRepository categoryRepository;
    private final AssetCreatorRepository assetCreatorRepository;
    private final CreatorRepository creatorRepository;
    private final ExternalIdRepository externalIdRepository;
    private final MediaTrackRepository mediaTrackRepository;
    private final MediaReviewRepository mediaReviewRepository;
    private final AssetAttachmentRepository assetAttachmentRepository;
    private final TransactionTemplate transactionTemplate;

    private static final ObjectMapper MAPPER = new ObjectMapper();

    @Transactional(readOnly = true)
    public Optional<Asset> getAsset(UUID id) {
        return assetRepository.findById(id);
    }

    @Transactional(readOnly = true)
    public List<Asset> getAllAssets() {
        return assetRepository.findAll();
    }

    @Transactional(readOnly = true)
    public List<AssetSummaryDTO> getAllAssetSummaries() {
        List<Asset> assets = assetRepository.findAllWithTagsAndCategories();
        List<UUID> assetIds = assets.stream().map(Asset::getId).toList();

        // 批量预加载 BookDetail
        Map<UUID, BookDetail> bookDetailMap = new HashMap<>();
        for (BookDetail bd : bookDetailRepository.findAll()) {
            bookDetailMap.put(bd.getAssetId(), bd);
        }

        // 批量预加载 Creators
        Map<UUID, String> creatorNameMap = new HashMap<>();
        for (Creator c : creatorRepository.findAll()) {
            creatorNameMap.put(c.getId(), c.getName());
        }

        // 批量预加载 AssetCreator（按 assetId 分组）
        Map<UUID, List<AssetCreator>> creatorsByAsset = assetCreatorRepository.findByAssetIdIn(assetIds)
                .stream().collect(Collectors.groupingBy(AssetCreator::getAssetId));

        // 批量预加载 AssetAttachment（按 assetId 分组）
        Map<UUID, List<AssetAttachment>> attsByAsset = assetAttachmentRepository.findByAssetIdIn(assetIds)
                .stream().collect(Collectors.groupingBy(a -> a.getAsset().getId()));

        List<AssetSummaryDTO> result = new ArrayList<>();
        for (Asset asset : assets) {
            UUID assetId = asset.getId();
            AssetSummaryDTO.AssetSummaryDTOBuilder builder = AssetSummaryDTO.builder()
                    .id(assetId)
                    .title(asset.getTitle())
                    .coverUrl(asset.getCoverUrl())
                    .mediaType(asset.getMediaType())
                    .publishYear(asset.getPublishYear());

            // Authors
            List<AssetCreator> acs = creatorsByAsset.getOrDefault(assetId, List.of());
            List<String> authors = new ArrayList<>();
            for (AssetCreator ac : acs) {
                if (ac.getRole() == CreatorRole.AUTHOR) {
                    String name = creatorNameMap.get(ac.getCreatorId());
                    if (name != null) authors.add(name);
                }
            }
            if (!authors.isEmpty()) builder.authors(String.join("、", authors));

            // BookDetail 字段
            BookDetail bd = bookDetailMap.get(assetId);
            if (bd != null) {
                if (bd.getWordCount() != null) builder.wordCount(bd.getWordCount());
                if (bd.getCompletionStatus() != null) builder.completionStatus(bd.getCompletionStatus());
            }

            // 分类名称（已通过 EntityGraph 预加载）
            List<String> categoryNames = asset.getCategories().stream()
                    .map(Category::getName).collect(Collectors.toList());
            if (!categoryNames.isEmpty()) builder.categoryNames(categoryNames);

            // 标签名称（已通过 EntityGraph 预加载）
            List<String> tagNames = asset.getTags().stream()
                    .map(Tag::getName).collect(Collectors.toList());
            if (!tagNames.isEmpty()) builder.tagNames(tagNames);

            // 封面代理 URL：优先用 primary COVER attachment 的 VFS URI
            List<AssetAttachment> atts = attsByAsset.getOrDefault(assetId, List.of());
            String coverProxyUrl = atts.stream()
                    .filter(a -> "COVER".equals(a.getAttachmentRole()))
                    .findFirst()
                    .map(AssetAttachment::getVfsUri)
                    .orElse(null);
            if (coverProxyUrl != null) builder.coverProxyUrl(coverProxyUrl);

            result.add(builder.build());
        }
        return result;
    }

    @Transactional(readOnly = true)
    public List<AssetFile> getAssetFiles(UUID assetId) {
        return assetFileRepository.findByAssetId(assetId);
    }

    @Transactional(readOnly = true)
    public AssetDetailResponse getAssetDetail(UUID id) {
        Asset asset = assetRepository.findById(id)
                .orElseThrow(() -> new IllegalArgumentException("Asset not found: " + id));

        List<AssetFile> files = assetFileRepository.findByAssetId(id);
        List<FileDetailDTO> fileList = files.stream().map(file -> {
            StorageNodeBriefDTO storageNode = storageNodeRepository.findById(file.getStorageNodeId())
                    .map(node -> new StorageNodeBriefDTO(node.getId(), node.getName(), node.getProviderType()))
                    .orElse(null);
            return new FileDetailDTO(
                    file.getId(), file.getFileName(), file.getRemotePath(),
                    file.getFileSize(), file.getMimeType(), file.getMediaFormat(),
                    file.getMediaCategory(), file.getMediaDetails(), storageNode
            );
        }).collect(Collectors.toList());

        BookDetail bookDetail = bookDetailRepository.findByAssetId(id).orElse(null);

        List<AssetCreator> assetCreators = assetCreatorRepository.findByAssetId(id);
        List<CreatorEntry> creators = assetCreators.stream().map(ac -> {
            String creatorName = creatorRepository.findById(ac.getCreatorId())
                    .map(Creator::getName).orElse("Unknown");
            return new CreatorEntry(ac.getCreatorId().toString(), creatorName, ac.getRole().name());
        }).collect(Collectors.toList());

        List<TagEntry> tags = asset.getTags().stream()
                .map(t -> new TagEntry(t.getId().toString(), t.getName()))
                .collect(Collectors.toList());

        List<CategoryEntry> categories = asset.getCategories().stream()
                .map(c -> new CategoryEntry(c.getId().toString(), c.getName(), c.getMediaType()))
                .collect(Collectors.toList());

        List<ExternalId> externalIds = externalIdRepository.findByAssetId(id);
        List<ExternalIdEntry> externalIdEntries = externalIds.stream()
                .map(e -> new ExternalIdEntry(e.getId().toString(), e.getSource(), e.getIdentifier(), e.getUrl()))
                .collect(Collectors.toList());

        List<MediaTrack> mediaTracks = mediaTrackRepository.findByAssetIdOrderByTrackIndexAsc(id);
        List<MediaReview> mediaReviews = mediaReviewRepository.findByAssetIdOrderByCreatedAtDesc(id);

        // Attachments + coverProxyUrl
        List<AssetAttachment> attachments = assetAttachmentRepository.findByAssetId(id);
        List<AssetAttachmentDTO> attachmentDTOs = attachments.stream().map(att -> {
            String vfsUri = att.getVfsUri();
            return AssetAttachmentDTO.builder()
                    .id(att.getId())
                    .assetId(att.getAsset() != null ? att.getAsset().getId() : null)
                    .storageNodeId(att.getStorageNode() != null ? att.getStorageNode().getId() : null)
                    .attachmentRole(att.getAttachmentRole())
                    .fileName(att.getFileName())
                    .relativePath(att.getRelativePath())
                    .isPrimary(att.getIsPrimary())
                    .mimeType(att.getMimeType())
                    .fileSize(att.getFileSize())
                    .sourceUrl(att.getSourceUrl())
                    .vfsUri(vfsUri)
                    .proxyUrl(vfsUri)  // VfsUriSerializer 自动转 VFS URI 为代理 URL
                    .build();
        }).collect(Collectors.toList());

        // 封面代理 URL：优先用 primary COVER attachment 的 VFS URI
        // 序列化时由 VfsUriSerializer 自动转为 HTTP 代理 URL
        String coverProxyUrl = attachments.stream()
                .filter(a -> "COVER".equals(a.getAttachmentRole()))
                .findFirst()  // 取第一个 COVER 附件（优先 primary，由 syncCoverUrl 保证）
                .map(AssetAttachment::getVfsUri)
                .orElse(null);

        AssetDetailResponse response = new AssetDetailResponse();
        response.setAsset(asset);
        response.setFiles(fileList);
        response.setBookDetail(bookDetail);
        response.setCreators(creators);
        response.setTags(tags);
        response.setCategories(categories);
        response.setExternalIds(externalIdEntries);
        response.setMediaTracks(mediaTracks);
        response.setMediaReviews(mediaReviews);
        response.setAttachments(attachmentDTOs);
        response.setCoverProxyUrl(coverProxyUrl);
        return response;
    }

    @Transactional
    public void deleteAsset(UUID id) {
        deleteAssetInternal(id);
    }

    private void deleteAssetInternal(UUID id) {
        Asset asset = assetRepository.findById(id).orElse(null);
        if (asset == null) return;

        // 清空多对多关联（asset_tags, asset_categories）
        asset.getTags().clear();
        asset.getCategories().clear();

        assetCreatorRepository.deleteByAssetId(id);
        bookDetailRepository.findByAssetId(id).ifPresent(bookDetailRepository::delete);
        externalIdRepository.deleteByAssetId(id);
        assetFileRepository.deleteByAssetId(id);

        // 删除附件（含物理文件）
        List<AssetAttachment> attachments = assetAttachmentRepository.findByAssetId(id);
        for (AssetAttachment att : attachments) {
            deletePhysicalFile(att);
        }
        assetAttachmentRepository.deleteByAssetId(id);

        assetRepository.deleteById(id);
        log.info("[AssetService] Deleted asset {} and related data", id);
    }

    /**
     * 删除附件的物理文件。
     * 删除失败仅记录警告，不阻止数据库记录的删除。
     */
    private void deletePhysicalFile(AssetAttachment attachment) {
        try {
            StorageNode node = attachment.getStorageNode();
            if (node == null || attachment.getRelativePath() == null) return;
            String basePath = resolveBasePath(node);
            java.nio.file.Path physicalFile = java.nio.file.Path.of(basePath, attachment.getRelativePath());
            if (java.nio.file.Files.exists(physicalFile)) {
                java.nio.file.Files.delete(physicalFile);
                log.info("[AssetService] Deleted physical file: {}", physicalFile);
            }
        } catch (Exception e) {
            log.warn("[AssetService] Failed to delete physical file for attachment {}: {}", attachment.getId(), e.getMessage());
        }
    }

    private String resolveBasePath(StorageNode node) {
        if (node.getBasePath() != null && !node.getBasePath().isBlank()) return node.getBasePath();
        return "/";
    }

    /**
     * 批量删除资产。
     * 每个资产在独立事务中删除，单个失败不影响其他资产。
     * 删除关联的产出文件（epub、封面等附件），但源文件（txt）不动。
     */
    public int batchDeleteAssets(List<UUID> ids) {
        int deleted = 0;
        for (UUID id : ids) {
            try {
                if (!assetRepository.existsById(id)) continue;
                transactionTemplate.executeWithoutResult(status -> deleteAssetInternal(id));
                deleted++;
            } catch (Exception e) {
                log.warn("[AssetService] Failed to delete asset {}: {}", id, e.getMessage());
            }
        }
        log.info("[AssetService] Batch delete: requested={}, deleted={}", ids.size(), deleted);
        return deleted;
    }

    @Transactional
    public Map<String, Object> updateAssetFull(UUID assetId, AssetUpdateFullRequest req) {
        Asset asset = assetRepository.findById(assetId)
                .orElseThrow(() -> new IllegalArgumentException("Asset not found: " + assetId));

        if (req.getTitle() != null) asset.setTitle(req.getTitle());
        if (req.getOriginalTitle() != null) asset.setOriginalTitle(req.getOriginalTitle());
        if (req.getTagline() != null) asset.setTagline(req.getTagline());
        if (req.getSummary() != null) asset.setSummary(req.getSummary());
        if (req.getCoverUrl() != null) asset.setCoverUrl(req.getCoverUrl());
        if (req.getMediaType() != null) {
            // 校验 mediaType 必须是 MediaCategory 枚举值
            try {
                com.unifiedmedia.cms.pipeline.core.MediaCategory.valueOf(req.getMediaType());
            } catch (IllegalArgumentException e) {
                throw new IllegalArgumentException("无效的 mediaType: '" + req.getMediaType()
                        + "'。有效值: " + java.util.Arrays.toString(com.unifiedmedia.cms.pipeline.core.MediaCategory.values()));
            }
            asset.setMediaType(req.getMediaType());
        }
        if (req.getPublishYear() != null) asset.setPublishYear(req.getPublishYear());
        assetRepository.save(asset);

        BookDetail bd = bookDetailRepository.findByAssetId(assetId)
                .orElseGet(() -> BookDetail.builder().assetId(assetId).build());
        bd.setLockedFields(parseLockedFields(req.getLockedFields()));

        bd.updateSubtitle(req.getSubtitle());
        bd.updatePublisher(req.getPublisher());
        bd.updateLanguage(req.getLanguage());
        bd.updateCompletionStatus(req.getCompletionStatus());
        bd.updateSeriesName(req.getSeriesName());
        bd.updatePages(req.getPages());
        bd.updateWordCount(req.getWordCount());
        bd.updateChapterCount(req.getChapterCount());
        bd.updateSeriesNumber(req.getSeriesNumber());
        bd.updateTotalBooks(req.getTotalBooks());
        bd.updateRating(req.getRating());
        if (req.getPublishedDate() != null && !req.getPublishedDate().isBlank()) {
            try {
                String dateStr = req.getPublishedDate().trim();
                // 支持多种格式：yyyy-MM-dd / yyyy-MM
                if (dateStr.length() >= 10) {
                    bd.updatePublishedDate(LocalDate.parse(dateStr.substring(0, 10)));
                } else if (dateStr.length() >= 7) {
                    bd.updatePublishedDate(LocalDate.parse(dateStr.substring(0, 7) + "-01"));
                }
            } catch (Exception e) {
                log.warn("[AssetService] Failed to parse publishedDate '{}': {}", req.getPublishedDate(), e.getMessage());
            }
        }

        bookDetailRepository.save(bd);

        // Tags: tagIds 和 tagNames 可同时传入，合并为全量替换
        if (req.getTagIds() != null || req.getTagNames() != null) {
            asset.getTags().clear();
            // 先按 ID 匹配
            if (req.getTagIds() != null) {
                for (String tagId : req.getTagIds()) {
                    try {
                        UUID id = UUID.fromString(tagId);
                        tagRepository.findById(id).ifPresent(t -> asset.getTags().add(t));
                    } catch (IllegalArgumentException e) {
                        log.warn("[AssetService] Invalid tag ID format '{}': {}", tagId, e.getMessage());
                    }
                }
            }
            // 再按 name 匹配（已存在则关联，不存在则自动创建）
            if (req.getTagNames() != null) {
                for (String tagName : req.getTagNames()) {
                    if (tagName == null || tagName.isBlank()) continue;
                    Tag tag = tagRepository.findByName(tagName.trim())
                            .orElseGet(() -> tagRepository.save(Tag.builder().name(tagName.trim()).build()));
                    asset.getTags().add(tag);
                }
            }
            assetRepository.save(asset);
        }

        // Categories: categoryIds 和 categoryNames 可同时传入，合并为全量替换
        if (req.getCategoryIds() != null || req.getCategoryNames() != null) {
            asset.getCategories().clear();
            String defaultMediaType = asset.getMediaType() != null ? asset.getMediaType() : "BOOK";
            // 先按 ID 匹配
            if (req.getCategoryIds() != null) {
                for (String catId : req.getCategoryIds()) {
                    try {
                        UUID id = UUID.fromString(catId);
                        categoryRepository.findById(id).ifPresent(c -> asset.getCategories().add(c));
                    } catch (IllegalArgumentException e) {
                        log.warn("[AssetService] Invalid category ID format '{}': {}", catId, e.getMessage());
                    }
                }
            }
            // 再按 name 匹配（已存在则关联，不存在则自动创建）
            // 支持格式: "分类名" 或 "分类名|mediaType"
            if (req.getCategoryNames() != null) {
                for (String catEntry : req.getCategoryNames()) {
                    if (catEntry == null || catEntry.isBlank()) continue;
                    String[] parts = catEntry.trim().split("\\|");
                    String catName = parts[0].trim();
                    String mediaType = parts.length > 1 ? parts[1].trim() : defaultMediaType;
                    Category cat = categoryRepository.findByNameAndMediaType(catName, mediaType)
                            .orElseGet(() -> categoryRepository.save(Category.builder().name(catName).mediaType(mediaType).build()));
                    asset.getCategories().add(cat);
                }
            }
            assetRepository.save(asset);
        }

        if (req.getCreators() != null) {
            assetCreatorRepository.deleteByAssetId(assetId);
            assetCreatorRepository.flush();
            for (var ref : req.getCreators()) {
                if (ref.getName() == null || ref.getName().isBlank()) continue;
                Creator creator = creatorRepository.findByName(ref.getName())
                        .orElseGet(() -> creatorRepository.save(Creator.builder().name(ref.getName()).build()));
                AssetCreator ac = AssetCreator.builder()
                        .assetId(assetId).creatorId(creator.getId())
                        .role(CreatorRole.fromLabel(ref.getRole()))
                        .build();
                assetCreatorRepository.save(ac);
            }
        }

        if (req.getExternalIds() != null) {
            externalIdRepository.deleteByAssetId(assetId);
            externalIdRepository.flush();
            for (var ref : req.getExternalIds()) {
                if (ref.getSource() == null || ref.getIdentifier() == null) continue;
                ExternalId ext = ExternalId.builder()
                        .assetId(assetId).source(ref.getSource()).identifier(ref.getIdentifier())
                        .build();
                externalIdRepository.save(ext);
            }
        }

        log.info("[AssetService] Full update completed for asset {}", assetId);
        return Map.of("success", true);
    }

    /**
     * 类型安全版本的 updateAssetFull — 返回 DTO 而非 Map。
     */
    @Transactional
    public AssetUpdateResponse updateAssetFullTyped(UUID assetId, AssetUpdateFullRequest req) {
        updateAssetFull(assetId, req);
        return new AssetUpdateResponse(true);
    }

    @Transactional(readOnly = true)
    public List<AssetRecommendation> getRecommendations(UUID assetId, int limit) {
        Asset asset = assetRepository.findById(assetId)
                .orElseThrow(() -> new IllegalArgumentException("Asset not found: " + assetId));

        Set<UUID> categoryIds = asset.getCategories().stream().map(Category::getId).collect(Collectors.toSet());
        Set<UUID> tagIds = asset.getTags().stream().map(Tag::getId).collect(Collectors.toSet());

        if (categoryIds.isEmpty() && tagIds.isEmpty()) return List.of();

        // 按 category 和 tag 在数据库层过滤候选资产（避免全量加载）
        Map<UUID, Asset> candidateMap = new LinkedHashMap<>();
        if (!categoryIds.isEmpty()) {
            for (Asset a : assetRepository.findBySharedCategories(new ArrayList<>(categoryIds), assetId)) {
                candidateMap.put(a.getId(), a);
            }
        }
        if (!tagIds.isEmpty()) {
            for (Asset a : assetRepository.findBySharedTags(new ArrayList<>(tagIds), assetId)) {
                candidateMap.putIfAbsent(a.getId(), a);
            }
        }

        if (candidateMap.isEmpty()) return List.of();

        // 按 overlap score 排序并取 top N
        return candidateMap.values().stream()
                .sorted((a, b) -> Integer.compare(
                        overlapScore(b, categoryIds, tagIds),
                        overlapScore(a, categoryIds, tagIds)))
                .limit(limit)
                .map(a -> new AssetRecommendation(a.getId(), a.getTitle(), a.getCoverUrl(), a.getMediaType()))
                .collect(Collectors.toList());
    }

    private int overlapScore(Asset a, Set<UUID> categoryIds, Set<UUID> tagIds) {
        int catOverlap = (int) a.getCategories().stream().filter(c -> categoryIds.contains(c.getId())).count();
        int tagOverlap = (int) a.getTags().stream().filter(t -> tagIds.contains(t.getId())).count();
        return catOverlap * 2 + tagOverlap;
    }

    private Set<String> parseLockedFields(String lockedFieldsJson) {
        if (lockedFieldsJson == null || lockedFieldsJson.isBlank()) return Set.of();
        try {
            return new HashSet<>(MAPPER.readValue(lockedFieldsJson, new TypeReference<List<String>>() {}));
        } catch (Exception e) {
            log.warn("Failed to parse lockedFields: {}", lockedFieldsJson);
            return Set.of();
        }
    }
}