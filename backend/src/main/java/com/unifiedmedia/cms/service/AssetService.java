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
import com.unifiedmedia.cms.dto.MergePreviewResponse;
import com.unifiedmedia.cms.dto.MergePreviewResponse.*;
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
    private final PipelineTaskRepository taskRepository;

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
                    file.getMediaCategory(), file.getMediaDetails(), file.getContentHash(), storageNode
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

    // ==================== 疑似重复检测 ====================

    /**
     * 查找与指定资产疑似重复的其他资产。
     * 信号来源：contentHash（强）、外部ID（强）、标题（中）。
     */
    @Transactional(readOnly = true)
    public List<Map<String, Object>> findDuplicates(UUID assetId) {
        List<Map<String, Object>> results = new ArrayList<>();

        // 信号1：contentHash 相同
        List<AssetFile> myFiles = assetFileRepository.findByAssetId(assetId);
        for (AssetFile f : myFiles) {
            if (f.getContentHash() != null) {
                List<AssetFile> matches = assetFileRepository.findByContentHash(f.getContentHash());
                for (AssetFile match : matches) {
                    if (!match.getAssetId().equals(assetId)) {
                        Optional<Asset> other = assetRepository.findById(match.getAssetId());
                        if (other.isPresent()) {
                            results.add(Map.of(
                                    "assetId", other.get().getId().toString(),
                                    "title", other.get().getTitle() != null ? other.get().getTitle() : "",
                                    "signal", "contentHash",
                                    "strength", "strong",
                                    "hash", f.getContentHash()
                            ));
                        }
                    }
                }
            }
        }

        // 信号2：外部 ID 相同
        List<ExternalId> myExtIds = externalIdRepository.findByAssetId(assetId);
        for (ExternalId ext : myExtIds) {
            List<ExternalId> matches = externalIdRepository.findBySourceAndIdentifier(ext.getSource(), ext.getIdentifier());
            for (ExternalId match : matches) {
                if (!match.getAssetId().equals(assetId)) {
                    Optional<Asset> other = assetRepository.findById(match.getAssetId());
                    if (other.isPresent()) {
                        results.add(Map.of(
                                "assetId", other.get().getId().toString(),
                                "title", other.get().getTitle() != null ? other.get().getTitle() : "",
                                "signal", ext.getSource(),
                                "strength", "strong",
                                "identifier", ext.getIdentifier()
                        ));
                    }
                }
            }
        }

        // 信号3：标题相同（先用标准化标题做数据库查询，再二次过滤）
        Asset myAsset = assetRepository.findById(assetId).orElse(null);
        if (myAsset != null && myAsset.getTitle() != null) {
            String normalizedTitle = normalizeTitle(myAsset.getTitle());
            // 先用原始标题做数据库查询（忽略大小写）
            List<Asset> titleMatches = assetRepository.findByTitleIgnoreCase(myAsset.getTitle(), assetId);
            for (Asset other : titleMatches) {
                boolean alreadyFound = results.stream()
                        .anyMatch(r -> r.get("assetId").equals(other.getId().toString()));
                if (!alreadyFound && normalizeTitle(other.getTitle()).equals(normalizedTitle)) {
                    results.add(Map.of(
                            "assetId", other.getId().toString(),
                            "title", other.getTitle(),
                            "signal", "title",
                            "strength", "medium"
                    ));
                }
            }
            // 如果标准化标题与原始不同（去掉了书名号等），再查一次标准化版本
            if (!normalizedTitle.equalsIgnoreCase(myAsset.getTitle().trim())) {
                List<Asset> normalizedMatches = assetRepository.findByTitleIgnoreCase(normalizedTitle, assetId);
                for (Asset other : normalizedMatches) {
                    boolean alreadyFound = results.stream()
                            .anyMatch(r -> r.get("assetId").equals(other.getId().toString()));
                    if (!alreadyFound && normalizeTitle(other.getTitle()).equals(normalizedTitle)) {
                        results.add(Map.of(
                                "assetId", other.getId().toString(),
                                "title", other.getTitle(),
                                "signal", "title",
                                "strength", "medium"
                        ));
                    }
                }
            }
        }

        return results;
    }

    private String normalizeTitle(String title) {
        if (title == null) return "";
        return title.replaceAll("[《》【】\\[\\]()（）]", " ")
                .replaceAll("\\s+", " ")
                .trim()
                .toLowerCase();
    }

    // ==================== 资产合并 ====================

    /**
     * 合并预览 — 对比目标资产与源资产的所有字段，返回自动合并和冲突字段。
     */
    @Transactional(readOnly = true)
    public MergePreviewResponse previewMerge(UUID targetId, List<UUID> sourceIds) {
        Asset target = assetRepository.findById(targetId)
                .orElseThrow(() -> new IllegalArgumentException("Target asset not found: " + targetId));

        List<Asset> sources = sourceIds.stream()
                .map(id -> assetRepository.findById(id)
                        .orElseThrow(() -> new IllegalArgumentException("Source asset not found: " + id)))
                .toList();

        // 校验 mediaType 一致
        for (Asset source : sources) {
            if (!target.getMediaType().equals(source.getMediaType())) {
                throw new IllegalArgumentException("Cannot merge assets of different mediaType: " + target.getMediaType() + " vs " + source.getMediaType());
            }
        }

        // 收集所有文件
        List<MergeFileEntry> fileEntries = new ArrayList<>();
        List<AssetFile> targetFiles = assetFileRepository.findByAssetId(targetId);
        for (AssetFile f : targetFiles) {
            fileEntries.add(MergeFileEntry.builder()
                    .fileId(f.getId()).assetId(targetId)
                    .fileName(f.getFileName()).mediaFormat(f.getMediaFormat())
                    .fileSize(f.getFileSize()).contentHash(f.getContentHash())
                    .attachmentRole(null).markedForDelete(false).build());
        }
        List<AssetAttachment> targetAtts = assetAttachmentRepository.findByAssetId(targetId);
        for (AssetAttachment a : targetAtts) {
            fileEntries.add(MergeFileEntry.builder()
                    .fileId(a.getId()).assetId(targetId)
                    .fileName(a.getFileName()).mediaFormat(null)
                    .fileSize(a.getFileSize()).contentHash(null)
                    .attachmentRole(a.getAttachmentRole()).markedForDelete(false).build());
        }
        for (Asset source : sources) {
            List<AssetFile> sourceFiles = assetFileRepository.findByAssetId(source.getId());
            for (AssetFile f : sourceFiles) {
                fileEntries.add(MergeFileEntry.builder()
                        .fileId(f.getId()).assetId(source.getId())
                        .fileName(f.getFileName()).mediaFormat(f.getMediaFormat())
                        .fileSize(f.getFileSize()).contentHash(f.getContentHash())
                        .attachmentRole(null).markedForDelete(false).build());
            }
            List<AssetAttachment> sourceAtts = assetAttachmentRepository.findByAssetId(source.getId());
            for (AssetAttachment a : sourceAtts) {
                fileEntries.add(MergeFileEntry.builder()
                        .fileId(a.getId()).assetId(source.getId())
                        .fileName(a.getFileName()).mediaFormat(null)
                        .fileSize(a.getFileSize()).contentHash(null)
                        .attachmentRole(a.getAttachmentRole()).markedForDelete(false).build());
            }
        }

        // 对比各字段
        List<MergeField> autoMerged = new ArrayList<>();
        List<MergeField> conflicts = new ArrayList<>();
        List<MergeCollectionField> collectionFields = new ArrayList<>();

        // Asset 级字段
        compareField("title", "标题", target.getTitle(), sources, Asset::getTitle, autoMerged, conflicts, targetId);
        compareField("summary", "简介", target.getSummary(), sources, Asset::getSummary, autoMerged, conflicts, targetId);
        compareField("coverUrl", "封面", target.getCoverUrl(), sources, Asset::getCoverUrl, autoMerged, conflicts, targetId);
        compareField("originalTitle", "原标题", target.getOriginalTitle(), sources, Asset::getOriginalTitle, autoMerged, conflicts, targetId);
        compareField("tagline", "标语", target.getTagline(), sources, Asset::getTagline, autoMerged, conflicts, targetId);

        // publishYear — 特殊处理：Integer 比较
        {
            String targetVal = target.getPublishYear() != null ? target.getPublishYear().toString() : null;
            List<SourceValue> sourceVals = sources.stream()
                    .map(s -> SourceValue.builder().assetId(s.getId())
                            .value(s.getPublishYear() != null ? s.getPublishYear().toString() : null).build())
                    .toList();
            classifyField("publishYear", "出版年份", targetVal, sourceVals, autoMerged, conflicts, targetId);
        }

        // BookDetail 级字段 — 先收集所有源的值，再一次性分类（避免 N 源产生重复条目）
        BookDetail targetBd = bookDetailRepository.findByAssetId(targetId).orElse(null);
        List<BookDetail> sourceBds = sources.stream()
                .map(s -> bookDetailRepository.findByAssetId(s.getId()).orElse(null))
                .toList();

        compareBdFieldMulti("subtitle", "副标题", targetBd, sourceBds, sources, BookDetail::getSubtitle, autoMerged, conflicts, targetId);
        compareBdFieldMulti("publisher", "出版社", targetBd, sourceBds, sources, BookDetail::getPublisher, autoMerged, conflicts, targetId);
        compareBdFieldMulti("language", "语言", targetBd, sourceBds, sources, BookDetail::getLanguage, autoMerged, conflicts, targetId);
        compareBdFieldMulti("completionStatus", "完结状态", targetBd, sourceBds, sources, BookDetail::getCompletionStatus, autoMerged, conflicts, targetId);
        compareBdFieldMulti("seriesName", "系列名", targetBd, sourceBds, sources, BookDetail::getSeriesName, autoMerged, conflicts, targetId);
        compareBdFieldMulti("seriesNumber", "系列编号", targetBd, sourceBds, sources,
                bd -> bd.getSeriesNumber() != null ? bd.getSeriesNumber().toString() : null,
                autoMerged, conflicts, targetId);
        compareBdFieldMulti("totalBooks", "总册数", targetBd, sourceBds, sources,
                bd -> bd.getTotalBooks() != null ? bd.getTotalBooks().toString() : null,
                autoMerged, conflicts, targetId);
        compareBdFieldMulti("wordCount", "字数", targetBd, sourceBds, sources,
                bd -> bd.getWordCount() != null ? bd.getWordCount().toString() : null,
                autoMerged, conflicts, targetId);
        compareBdFieldMulti("chapterCount", "章节数", targetBd, sourceBds, sources,
                bd -> bd.getChapterCount() != null ? bd.getChapterCount().toString() : null,
                autoMerged, conflicts, targetId);
        compareBdFieldMulti("pages", "页数", targetBd, sourceBds, sources,
                bd -> bd.getPages() != null ? bd.getPages().toString() : null,
                autoMerged, conflicts, targetId);
        compareBdFieldMulti("rating", "评分", targetBd, sourceBds, sources,
                bd -> bd.getRating() != null ? bd.getRating().toString() : null,
                autoMerged, conflicts, targetId);
        compareBdFieldMulti("publishedDate", "出版日期", targetBd, sourceBds, sources,
                bd -> bd.getPublishedDate() != null ? bd.getPublishedDate().toString() : null,
                autoMerged, conflicts, targetId);

        // 集合字段对比（分类、标签、创作者、外部ID）— 合并策略为取并集
        // 分类
        List<String> targetCats = target.getCategories().stream().map(Category::getName).sorted().toList();
        List<CollectionSourceValues> sourceCats = new ArrayList<>();
        Set<String> allCatValues = new LinkedHashSet<>(targetCats);
        for (Asset source : sources) {
            List<String> vals = source.getCategories().stream().map(Category::getName).sorted().toList();
            sourceCats.add(CollectionSourceValues.builder().assetId(source.getId()).values(vals).build());
            allCatValues.addAll(vals);
        }
        collectionFields.add(buildCollectionField("categories", "分类", targetCats, sourceCats));

        // 标签
        List<String> targetTags = target.getTags().stream().map(Tag::getName).sorted().toList();
        List<CollectionSourceValues> sourceTags = new ArrayList<>();
        for (Asset source : sources) {
            List<String> vals = source.getTags().stream().map(Tag::getName).sorted().toList();
            sourceTags.add(CollectionSourceValues.builder().assetId(source.getId()).values(vals).build());
        }
        collectionFields.add(buildCollectionField("tags", "标签", targetTags, sourceTags));

        // 创作者
        List<AssetCreator> targetAcs = assetCreatorRepository.findByAssetId(targetId);
        Map<String, String> targetCreatorMap = new LinkedHashMap<>();
        for (AssetCreator ac : targetAcs) {
            creatorRepository.findById(ac.getCreatorId()).ifPresent(c ->
                    targetCreatorMap.put(c.getName() + "(" + ac.getRole().getLabel() + ")", ac.getRole().getLabel()));
        }
        List<String> targetCreatorNames = targetCreatorMap.keySet().stream().sorted().toList();
        List<CollectionSourceValues> sourceCreatorVals = new ArrayList<>();
        for (Asset source : sources) {
            List<AssetCreator> sacs = assetCreatorRepository.findByAssetId(source.getId());
            Map<String, String> sMap = new LinkedHashMap<>();
            for (AssetCreator ac : sacs) {
                creatorRepository.findById(ac.getCreatorId()).ifPresent(c ->
                        sMap.put(c.getName() + "(" + ac.getRole().getLabel() + ")", ac.getRole().getLabel()));
            }
            sourceCreatorVals.add(CollectionSourceValues.builder().assetId(source.getId())
                    .values(sMap.keySet().stream().sorted().toList()).build());
        }
        collectionFields.add(buildCollectionField("creators", "创作者", targetCreatorNames, sourceCreatorVals));

        // 外部 ID
        List<ExternalId> targetExtIds = externalIdRepository.findByAssetId(targetId);
        List<String> targetExtIdNames = targetExtIds.stream()
                .map(e -> e.getSource() + ":" + e.getIdentifier()).sorted().toList();
        List<CollectionSourceValues> sourceExtIdVals = new ArrayList<>();
        for (Asset source : sources) {
            List<ExternalId> sexIds = externalIdRepository.findByAssetId(source.getId());
            sourceExtIdVals.add(CollectionSourceValues.builder().assetId(source.getId())
                    .values(sexIds.stream().map(e -> e.getSource() + ":" + e.getIdentifier()).sorted().toList()).build());
        }
        collectionFields.add(buildCollectionField("externalIds", "外部ID", targetExtIdNames, sourceExtIdVals));

        // 过滤掉空集合字段
        collectionFields.removeIf(Objects::isNull);

        return MergePreviewResponse.builder()
                .targetId(targetId)
                .sourceIds(sourceIds)
                .autoMergedFields(autoMerged)
                .conflictFields(conflicts)
                .collectionFields(collectionFields)
                .files(fileEntries)
                .canAutoMerge(conflicts.isEmpty())
                .build();
    }

    /**
     * 自动合并 — 高置信度场景（外部 ID 完全匹配），不需要用户确认。
     * 元数据取并集/有值优先，文件全部保留。
     */
    @Transactional
    public void autoMerge(UUID targetId, List<UUID> sourceIds) {
        doMerge(targetId, sourceIds, Map.of(), Set.of(), Map.of());
    }

    /**
     * 手动合并 — 用户提供冲突解决方案和文件删除决策。
     */
    @Transactional
    public void manualMerge(UUID targetId, List<UUID> sourceIds,
                            Map<String, UUID> conflictResolutions,
                            Set<UUID> filesToDelete,
                            Map<String, List<String>> collectionResolutions) {
        doMerge(targetId, sourceIds,
                conflictResolutions != null ? conflictResolutions : Map.of(),
                filesToDelete != null ? filesToDelete : Set.of(),
                collectionResolutions != null ? collectionResolutions : Map.of());
    }

    private void doMerge(UUID targetId, List<UUID> sourceIds,
                         Map<String, UUID> conflictResolutions,
                         Set<UUID> filesToDelete,
                         Map<String, List<String>> collectionResolutions) {
        Asset target = assetRepository.findById(targetId)
                .orElseThrow(() -> new IllegalArgumentException("Target asset not found: " + targetId));

        for (UUID sourceId : sourceIds) {
            Asset source = assetRepository.findById(sourceId)
                    .orElseThrow(() -> new IllegalArgumentException("Source asset not found: " + sourceId));

            if (!target.getMediaType().equals(source.getMediaType())) {
                throw new IllegalArgumentException("Cannot merge assets of different mediaType");
            }

            // 1. 冲突字段 — 按 conflictResolutions 决策，未指定的保留 target
            resolveConflictFields(target, source, conflictResolutions);

            // 2. 集合数据合并 — 按 collectionResolutions 决策（无则取并集）
            applyCollectionResolutions(target, source, collectionResolutions);

            // 5. BookDetail 合并
            mergeBookDetail(targetId, sourceId, conflictResolutions);

            // 6. 迁移 AssetFile
            List<AssetFile> sourceFiles = assetFileRepository.findByAssetId(sourceId);
            for (AssetFile f : sourceFiles) {
                if (!filesToDelete.contains(f.getId())) {
                    f.setAssetId(targetId);
                }
            }
            assetFileRepository.saveAll(sourceFiles);

            // 7. 迁移 AssetAttachment
            List<AssetAttachment> sourceAtts = assetAttachmentRepository.findByAssetId(sourceId);
            for (AssetAttachment att : sourceAtts) {
                if (!filesToDelete.contains(att.getId())) {
                    att.setAsset(target);
                }
            }
            assetAttachmentRepository.saveAll(sourceAtts);

            // 8. 删除用户标记的文件
            for (UUID fileId : filesToDelete) {
                assetFileRepository.findById(fileId).ifPresent(f -> {
                    if (f.getAssetId().equals(sourceId)) assetFileRepository.delete(f);
                });
                assetAttachmentRepository.findById(fileId).ifPresent(a -> {
                    if (a.getAsset() != null && a.getAsset().getId().equals(sourceId)) {
                        deletePhysicalFile(a);
                        assetAttachmentRepository.delete(a);
                    }
                });
            }

            // 9. 迁移 PipelineTask.assetId
            taskRepository.bulkUpdateAssetId(sourceId, targetId);

            // 10. 删除源资产（数据删除，文件已迁移或按用户决策删除）
            deleteAssetInternal(sourceId);

            log.info("[AssetService] Merged source asset {} into target {}", sourceId, targetId);
        }

        assetRepository.save(target);
    }

    /**
     * 集合字段合并 — 按用户决策或默认取并集。
     * collectionResolutions: key=字段名(categories/tags/creators/externalIds), value=最终值列表
     * 如果用户没指定，则取并集。
     */
    private void applyCollectionResolutions(Asset target, Asset source,
                                            Map<String, List<String>> collectionResolutions) {
        UUID targetId = target.getId();
        UUID sourceId = source.getId();

        // --- 分类 ---
        List<String> resolvedCats = collectionResolutions.get("categories");
        if (resolvedCats != null) {
            // 用户指定了最终分类列表 — 先清空再按列表加回
            target.getCategories().clear();
            List<Category> allCats = categoryRepository.findByNameIn(resolvedCats);
            for (Category c : allCats) {
                if (resolvedCats.contains(c.getName())) target.getCategories().add(c);
            }
        } else {
            // 默认取并集
            source.getCategories().forEach(c -> target.getCategories().add(c));
        }

        // --- 标签 ---
        List<String> resolvedTags = collectionResolutions.get("tags");
        if (resolvedTags != null) {
            target.getTags().clear();
            List<Tag> allTags = tagRepository.findByNameIn(resolvedTags);
            for (Tag t : allTags) {
                if (resolvedTags.contains(t.getName())) target.getTags().add(t);
            }
        } else {
            source.getTags().forEach(t -> target.getTags().add(t));
        }

        // --- 创作者 ---
        List<String> resolvedCreators = collectionResolutions.get("creators");
        if (resolvedCreators != null) {
            // 用户指定了最终创作者列表 — 先删除目标的所有，再按列表加回
            List<AssetCreator> existingAcs = assetCreatorRepository.findByAssetId(targetId);
            // 保留不在 resolvedCreators 中的将被删除
            Set<String> resolvedSet = new HashSet<>(resolvedCreators);
            for (AssetCreator ac : existingAcs) {
                String display = creatorRepository.findById(ac.getCreatorId())
                        .map(c -> c.getName() + "(" + ac.getRole().getLabel() + ")").orElse("");
                if (!resolvedSet.contains(display)) {
                    assetCreatorRepository.delete(ac);
                }
            }
            // 添加缺失的
            mergeCreators(targetId, sourceId);
        } else {
            mergeCreators(targetId, sourceId);
        }

        // --- 外部 ID ---
        List<String> resolvedExtIds = collectionResolutions.get("externalIds");
        if (resolvedExtIds != null) {
            // 用户指定了最终外部 ID 列表 — 删除不在列表中的
            List<ExternalId> existingExts = externalIdRepository.findByAssetId(targetId);
            Set<String> resolvedSet = new HashSet<>(resolvedExtIds);
            for (ExternalId ext : existingExts) {
                String display = ext.getSource() + ":" + ext.getIdentifier();
                if (!resolvedSet.contains(display)) {
                    externalIdRepository.delete(ext);
                }
            }
            // 添加源资产的（并集）
            mergeExternalIds(targetId, sourceId);
        } else {
            mergeExternalIds(targetId, sourceId);
        }
    }

    /**
     * 冲突字段解决 — 按 conflictResolutions 选择以哪个为准。
     */
    private void resolveConflictFields(Asset target, Asset source, Map<String, UUID> conflictResolutions) {
        UUID chosenAssetId = conflictResolutions.get("title");
        if (source.getId().equals(chosenAssetId) && source.getTitle() != null) {
            target.setTitle(source.getTitle());
        }
        chosenAssetId = conflictResolutions.get("summary");
        if (source.getId().equals(chosenAssetId) && source.getSummary() != null) {
            target.setSummary(source.getSummary());
        }
        chosenAssetId = conflictResolutions.get("coverUrl");
        if (source.getId().equals(chosenAssetId) && source.getCoverUrl() != null) {
            target.setCoverUrl(source.getCoverUrl());
        }
        chosenAssetId = conflictResolutions.get("originalTitle");
        if (source.getId().equals(chosenAssetId) && source.getOriginalTitle() != null) {
            target.setOriginalTitle(source.getOriginalTitle());
        }
        chosenAssetId = conflictResolutions.get("tagline");
        if (source.getId().equals(chosenAssetId) && source.getTagline() != null) {
            target.setTagline(source.getTagline());
        }
        chosenAssetId = conflictResolutions.get("publishYear");
        if (source.getId().equals(chosenAssetId) && source.getPublishYear() != null) {
            target.setPublishYear(source.getPublishYear());
        }
    }

    /**
     * 合并创作者 — 取并集。
     */
    private void mergeCreators(UUID targetId, UUID sourceId) {
        List<AssetCreator> sourceCreators = assetCreatorRepository.findByAssetId(sourceId);
        List<AssetCreator> targetCreators = assetCreatorRepository.findByAssetId(targetId);

        // 已有的 (creatorId + role) 组合
        Set<String> existingKeys = targetCreators.stream()
                .map(ac -> ac.getCreatorId() + ":" + ac.getRole().name())
                .collect(Collectors.toSet());

        for (AssetCreator ac : sourceCreators) {
            String key = ac.getCreatorId() + ":" + ac.getRole().name();
            if (!existingKeys.contains(key)) {
                AssetCreator newAc = AssetCreator.builder()
                        .assetId(targetId)
                        .creatorId(ac.getCreatorId())
                        .role(ac.getRole())
                        .build();
                assetCreatorRepository.save(newAc);
                existingKeys.add(key);
            }
        }
    }

    /**
     * 合并外部 ID — 取并集（同 source 覆盖）。
     */
    private void mergeExternalIds(UUID targetId, UUID sourceId) {
        List<ExternalId> sourceExtIds = externalIdRepository.findByAssetId(sourceId);
        List<ExternalId> targetExtIds = externalIdRepository.findByAssetId(targetId);

        Set<String> existingSources = targetExtIds.stream()
                .map(ExternalId::getSource)
                .collect(Collectors.toSet());

        for (ExternalId ext : sourceExtIds) {
            if (!existingSources.contains(ext.getSource())) {
                ExternalId newExt = ExternalId.builder()
                        .assetId(targetId)
                        .source(ext.getSource())
                        .identifier(ext.getIdentifier())
                        .url(ext.getUrl())
                        .build();
                externalIdRepository.save(newExt);
                existingSources.add(ext.getSource());
            }
        }
    }

    /**
     * 合并 BookDetail — 冲突字段按 conflictResolutions 决策，不冲突的有值优先。
     */
    private void mergeBookDetail(UUID targetId, UUID sourceId, Map<String, UUID> conflictResolutions) {
        BookDetail targetBd = bookDetailRepository.findByAssetId(targetId).orElse(null);
        BookDetail sourceBd = bookDetailRepository.findByAssetId(sourceId).orElse(null);
        if (sourceBd == null) return;
        if (targetBd == null) {
            // target 没有 BookDetail，直接迁移
            sourceBd.setAssetId(targetId);
            bookDetailRepository.save(sourceBd);
            return;
        }

        // 不冲突的字段：有值优先（target 有值就保留，没有就从 source 取）
        if (targetBd.getSubtitle() == null && sourceBd.getSubtitle() != null) targetBd.setSubtitle(sourceBd.getSubtitle());
        if (targetBd.getPublisher() == null && sourceBd.getPublisher() != null) targetBd.setPublisher(sourceBd.getPublisher());
        if (targetBd.getLanguage() == null && sourceBd.getLanguage() != null) targetBd.setLanguage(sourceBd.getLanguage());
        if (targetBd.getCompletionStatus() == null && sourceBd.getCompletionStatus() != null) targetBd.setCompletionStatus(sourceBd.getCompletionStatus());
        if (targetBd.getSeriesName() == null && sourceBd.getSeriesName() != null) targetBd.setSeriesName(sourceBd.getSeriesName());
        if (targetBd.getSeriesNumber() == null && sourceBd.getSeriesNumber() != null) targetBd.setSeriesNumber(sourceBd.getSeriesNumber());
        if (targetBd.getTotalBooks() == null && sourceBd.getTotalBooks() != null) targetBd.setTotalBooks(sourceBd.getTotalBooks());
        if (targetBd.getWordCount() == null && sourceBd.getWordCount() != null) targetBd.setWordCount(sourceBd.getWordCount());
        if (targetBd.getChapterCount() == null && sourceBd.getChapterCount() != null) targetBd.setChapterCount(sourceBd.getChapterCount());
        if (targetBd.getPages() == null && sourceBd.getPages() != null) targetBd.setPages(sourceBd.getPages());
        if (targetBd.getRating() == null && sourceBd.getRating() != null) targetBd.setRating(sourceBd.getRating());
        if (targetBd.getPublishedDate() == null && sourceBd.getPublishedDate() != null) targetBd.setPublishedDate(sourceBd.getPublishedDate());

        // 冲突字段：按 conflictResolutions 覆盖
        UUID chosenId;
        chosenId = conflictResolutions.get("subtitle");
        if (sourceId.equals(chosenId) && sourceBd.getSubtitle() != null) targetBd.setSubtitle(sourceBd.getSubtitle());
        chosenId = conflictResolutions.get("publisher");
        if (sourceId.equals(chosenId) && sourceBd.getPublisher() != null) targetBd.setPublisher(sourceBd.getPublisher());
        chosenId = conflictResolutions.get("language");
        if (sourceId.equals(chosenId) && sourceBd.getLanguage() != null) targetBd.setLanguage(sourceBd.getLanguage());
        chosenId = conflictResolutions.get("completionStatus");
        if (sourceId.equals(chosenId) && sourceBd.getCompletionStatus() != null) targetBd.setCompletionStatus(sourceBd.getCompletionStatus());
        chosenId = conflictResolutions.get("seriesName");
        if (sourceId.equals(chosenId) && sourceBd.getSeriesName() != null) targetBd.setSeriesName(sourceBd.getSeriesName());
        chosenId = conflictResolutions.get("seriesNumber");
        if (sourceId.equals(chosenId) && sourceBd.getSeriesNumber() != null) targetBd.setSeriesNumber(sourceBd.getSeriesNumber());
        chosenId = conflictResolutions.get("totalBooks");
        if (sourceId.equals(chosenId) && sourceBd.getTotalBooks() != null) targetBd.setTotalBooks(sourceBd.getTotalBooks());
        chosenId = conflictResolutions.get("wordCount");
        if (sourceId.equals(chosenId) && sourceBd.getWordCount() != null) targetBd.setWordCount(sourceBd.getWordCount());
        chosenId = conflictResolutions.get("chapterCount");
        if (sourceId.equals(chosenId) && sourceBd.getChapterCount() != null) targetBd.setChapterCount(sourceBd.getChapterCount());
        chosenId = conflictResolutions.get("pages");
        if (sourceId.equals(chosenId) && sourceBd.getPages() != null) targetBd.setPages(sourceBd.getPages());
        chosenId = conflictResolutions.get("rating");
        if (sourceId.equals(chosenId) && sourceBd.getRating() != null) targetBd.setRating(sourceBd.getRating());
        chosenId = conflictResolutions.get("publishedDate");
        if (sourceId.equals(chosenId) && sourceBd.getPublishedDate() != null) targetBd.setPublishedDate(sourceBd.getPublishedDate());

        bookDetailRepository.save(targetBd);
    }

    // ==================== 合并辅助方法 ====================

    /**
     * 构建集合字段的对比数据 — 计算 targetOnly / sourceOnly / common。
     */
    private MergeCollectionField buildCollectionField(String fieldName, String fieldLabel,
                                                      List<String> targetValues,
                                                      List<CollectionSourceValues> sourceValues) {
        Set<String> targetSet = new LinkedHashSet<>(targetValues);
        Set<String> allSourceValues = new LinkedHashSet<>();
        for (CollectionSourceValues sv : sourceValues) {
            allSourceValues.addAll(sv.getValues());
        }

        List<String> common = targetSet.stream()
                .filter(allSourceValues::contains).sorted().toList();
        List<String> targetOnly = targetSet.stream()
                .filter(v -> !allSourceValues.contains(v)).sorted().toList();
        List<String> sourceOnly = allSourceValues.stream()
                .filter(v -> !targetSet.contains(v)).sorted().toList();

        // 如果没有任何值，不展示
        if (targetSet.isEmpty() && allSourceValues.isEmpty()) return null;

        // 合并预览：默认取并集
        Set<String> mergedSet = new LinkedHashSet<>(targetSet);
        mergedSet.addAll(allSourceValues);
        List<String> mergedValues = mergedSet.stream().sorted().toList();

        return MergeCollectionField.builder()
                .fieldName(fieldName)
                .fieldLabel(fieldLabel)
                .targetValues(targetValues)
                .sourceValues(sourceValues)
                .targetOnly(targetOnly)
                .sourceOnly(sourceOnly)
                .common(common)
                .mergedValues(mergedValues)
                .build();
    }

    private void compareField(String fieldName, String fieldLabel,
                             String targetValue, List<Asset> sources,
                             java.util.function.Function<Asset, String> extractor,
                             List<MergeField> autoMerged, List<MergeField> conflicts,
                             UUID targetId) {
        List<SourceValue> sourceVals = sources.stream()
                .map(s -> SourceValue.builder().assetId(s.getId()).value(extractor.apply(s)).build())
                .toList();
        classifyField(fieldName, fieldLabel, targetValue, sourceVals, autoMerged, conflicts, targetId);
    }

    private void compareBdField(String fieldName, String fieldLabel,
                                BookDetail targetBd, BookDetail sourceBd,
                                java.util.function.Function<BookDetail, String> extractor,
                                List<MergeField> autoMerged, List<MergeField> conflicts,
                                UUID targetId, UUID sourceId) {
        String targetVal = targetBd != null ? extractor.apply(targetBd) : null;
        String sourceVal = sourceBd != null ? extractor.apply(sourceBd) : null;
        classifyField(fieldName, fieldLabel, targetVal,
                List.of(SourceValue.builder().assetId(sourceId).value(sourceVal).build()),
                autoMerged, conflicts, targetId);
    }

    /** N 源版 BookDetail 字段对比 — 收集所有源的值后一次性分类 */
    private void compareBdFieldMulti(String fieldName, String fieldLabel,
                                     BookDetail targetBd, List<BookDetail> sourceBds, List<Asset> sources,
                                     java.util.function.Function<BookDetail, String> extractor,
                                     List<MergeField> autoMerged, List<MergeField> conflicts,
                                     UUID targetId) {
        String targetVal = targetBd != null ? extractor.apply(targetBd) : null;
        List<SourceValue> sourceVals = new ArrayList<>();
        for (int i = 0; i < sources.size(); i++) {
            BookDetail sbd = i < sourceBds.size() ? sourceBds.get(i) : null;
            String val = sbd != null ? extractor.apply(sbd) : null;
            sourceVals.add(SourceValue.builder().assetId(sources.get(i).getId()).value(val).build());
        }
        classifyField(fieldName, fieldLabel, targetVal, sourceVals, autoMerged, conflicts, targetId);
    }

    /**
     * 分类字段为自动合并或冲突。
     * 规则：
     * - target 有值且 source 也有值且不同 → 冲突
     * - target 有值 source 无值 → 自动合并（保留 target）
     * - target 无值 source 有值 → 自动合并（取 source）
     * - 都无值 → 不展示
     * - 值相同 → 自动合并
     */
    private void classifyField(String fieldName, String fieldLabel,
                               String targetValue, List<SourceValue> sourceValues,
                               List<MergeField> autoMerged, List<MergeField> conflicts,
                               UUID targetId) {
        boolean anySourceHasValue = sourceValues.stream().anyMatch(sv -> sv.getValue() != null && !sv.getValue().isBlank());
        boolean targetHasValue = targetValue != null && !targetValue.isBlank();

        // 都无值 — 不展示
        if (!targetHasValue && !anySourceHasValue) return;

        // 检查是否有冲突
        boolean conflict = false;
        if (targetHasValue) {
            for (SourceValue sv : sourceValues) {
                if (sv.getValue() != null && !sv.getValue().equals(targetValue)) {
                    conflict = true;
                    break;
                }
            }
        }

        MergeField field = MergeField.builder()
                .fieldName(fieldName)
                .fieldLabel(fieldLabel)
                .targetValue(targetValue)
                .sourceValues(sourceValues)
                .conflict(conflict)
                .build();

        if (conflict) {
            conflicts.add(field);
        } else {
            autoMerged.add(field);
        }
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