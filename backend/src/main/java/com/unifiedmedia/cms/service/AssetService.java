package com.unifiedmedia.cms.service;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.unifiedmedia.cms.dto.AssetDetailResponse;
import com.unifiedmedia.cms.dto.AssetDetailResponse.*;
import com.unifiedmedia.cms.dto.AssetAttachmentDTO;
import com.unifiedmedia.cms.dto.AssetRecommendation;
import com.unifiedmedia.cms.dto.AssetSummaryDto;
import com.unifiedmedia.cms.dto.AssetUpdateFullRequest;
import com.unifiedmedia.cms.entity.*;
import com.unifiedmedia.cms.repository.*;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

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
    public List<AssetSummaryDto> getAllAssetSummaries() {
        List<Asset> assets = assetRepository.findAll();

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

        List<AssetSummaryDto> result = new ArrayList<>();
        for (Asset asset : assets) {
            UUID assetId = asset.getId();
            AssetSummaryDto.AssetSummaryDtoBuilder builder = AssetSummaryDto.builder()
                    .id(assetId)
                    .title(asset.getTitle())
                    .coverUrl(asset.getCoverUrl())
                    .mediaType(asset.getMediaType())
                    .publishYear(asset.getPublishYear());

            // Authors
            List<AssetCreator> acs = assetCreatorRepository.findByAssetId(assetId);
            List<String> authors = new ArrayList<>();
            for (AssetCreator ac : acs) {
                if ("作者".equals(ac.getRole()) || ac.getRole() == null) {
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

            // 分类名称
            List<String> categoryNames = asset.getCategories().stream()
                    .map(Category::getName).collect(Collectors.toList());
            if (!categoryNames.isEmpty()) builder.categoryNames(categoryNames);

            // 标签名称
            List<String> tagNames = asset.getTags().stream()
                    .map(Tag::getName).collect(Collectors.toList());
            if (!tagNames.isEmpty()) builder.tagNames(tagNames);

            // 封面代理 URL：优先用 primary COVER attachment 的 VFS URI
            // 序列化时由 VfsUriSerializer 自动转为 HTTP 代理 URL
            List<AssetAttachment> atts = assetAttachmentRepository.findByAssetId(assetId);
            String coverProxyUrl = atts.stream()
                    .filter(a -> "COVER".equals(a.getAttachmentRole()))
                    .findFirst()  // 取第一个 COVER 附件（优先 primary，由 syncCoverUrl 保证）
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
        List<FileDetailDto> fileList = files.stream().map(file -> {
            StorageNodeBriefDto storageNode = storageNodeRepository.findById(file.getStorageNodeId())
                    .map(node -> new StorageNodeBriefDto(node.getId(), node.getName(), node.getProviderType()))
                    .orElse(null);
            return new FileDetailDto(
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
            return new CreatorEntry(ac.getCreatorId().toString(), creatorName, ac.getRole());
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
    public Asset updateAsset(UUID id, Map<String, Object> body) {
        Asset asset = assetRepository.findById(id)
                .orElseThrow(() -> new IllegalArgumentException("Asset not found: " + id));
        if (body.get("title") != null) asset.setTitle((String) body.get("title"));
        if (body.get("summary") != null) asset.setSummary((String) body.get("summary"));
        if (body.get("publishYear") != null) asset.setPublishYear((Integer) body.get("publishYear"));
        if (body.get("coverUrl") != null) asset.setCoverUrl((String) body.get("coverUrl"));
        return assetRepository.save(asset);
    }

    @Transactional
    public void deleteAsset(UUID id) {
        Asset asset = assetRepository.findById(id).orElse(null);
        if (asset == null) return;

        // 清空多对多关联（asset_tags, asset_categories）
        asset.getTags().clear();
        asset.getCategories().clear();

        assetCreatorRepository.deleteByAssetId(id);
        bookDetailRepository.findByAssetId(id).ifPresent(bookDetailRepository::delete);
        externalIdRepository.deleteByAssetId(id);
        assetFileRepository.deleteByAssetId(id);
        // 删除附件（epub、封面等产出物，源文件不动）
        assetAttachmentRepository.findByAssetId(id).forEach(att ->
                assetAttachmentRepository.deleteById(att.getId()));
        assetRepository.deleteById(id);
        log.info("[AssetService] Deleted asset {} and related data", id);
    }

    /**
     * 批量删除资产。
     * 删除关联的产出文件（epub、封面等附件），但源文件（txt）不动。
     */
    @Transactional
    public int batchDeleteAssets(List<UUID> ids) {
        int deleted = 0;
        for (UUID id : ids) {
            try {
                deleteAsset(id);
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
        if (req.getMediaType() != null) asset.setMediaType(req.getMediaType());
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
            try { bd.updatePublishedDate(LocalDate.parse(req.getPublishedDate() + "-01")); } catch (Exception ignored) {}
        }

        bookDetailRepository.save(bd);

        if (req.getTagIds() != null) {
            asset.getTags().clear();
            for (String tagId : req.getTagIds()) {
                try {
                    UUID id = UUID.fromString(tagId);
                    tagRepository.findById(id).ifPresent(t -> asset.getTags().add(t));
                } catch (IllegalArgumentException ignored) {}
            }
            assetRepository.save(asset);
        }

        if (req.getCategoryIds() != null) {
            asset.getCategories().clear();
            for (String catId : req.getCategoryIds()) {
                try {
                    UUID id = UUID.fromString(catId);
                    categoryRepository.findById(id).ifPresent(c -> asset.getCategories().add(c));
                } catch (IllegalArgumentException ignored) {}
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
                        .assetId(assetId).creatorId(creator.getId()).role(ref.getRole() != null ? ref.getRole() : "作者")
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

    @Transactional(readOnly = true)
    public List<AssetRecommendation> getRecommendations(UUID assetId, int limit) {
        Asset asset = assetRepository.findById(assetId)
                .orElseThrow(() -> new IllegalArgumentException("Asset not found: " + assetId));

        // Collect IDs from same categories and tags, excluding the current asset
        Set<UUID> categoryIds = asset.getCategories().stream().map(Category::getId).collect(Collectors.toSet());
        Set<UUID> tagIds = asset.getTags().stream().map(Tag::getId).collect(Collectors.toSet());

        List<Asset> candidates = assetRepository.findAll().stream()
                .filter(a -> !a.getId().equals(assetId))
                .filter(a -> {
                    // Score: share at least one category or tag
                    boolean sharesCategory = a.getCategories().stream()
                            .anyMatch(c -> categoryIds.contains(c.getId()));
                    boolean sharesTag = a.getTags().stream()
                            .anyMatch(t -> tagIds.contains(t.getId()));
                    return sharesCategory || sharesTag;
                })
                .sorted((a, b) -> {
                    // Higher overlap score first
                    int scoreA = overlapScore(a, categoryIds, tagIds);
                    int scoreB = overlapScore(b, categoryIds, tagIds);
                    return Integer.compare(scoreB, scoreA);
                })
                .limit(limit)
                .collect(Collectors.toList());

        return candidates.stream()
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