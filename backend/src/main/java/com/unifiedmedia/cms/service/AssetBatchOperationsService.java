package com.unifiedmedia.cms.service;

import com.unifiedmedia.cms.content.ContentResourceException;
import com.unifiedmedia.cms.entity.Asset;
import com.unifiedmedia.cms.entity.AssetContentVersion;
import com.unifiedmedia.cms.entity.Tag;
import com.unifiedmedia.cms.content.BookFormatDownloadService;
import com.unifiedmedia.cms.repository.AssetContentVersionRepository;
import com.unifiedmedia.cms.repository.AssetRepository;
import com.unifiedmedia.cms.repository.TagRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.*;

/**
 * D01 资料库批量操作（批量打标签、批量转 EPUB）：
 * 逐件独立边界执行，明确区分成功项与失败项原因，允许前端仅重试失败项并直达生成的运行记录。
 */
@Service
@RequiredArgsConstructor
public class AssetBatchOperationsService {

    public static final int MAX_BATCH_SIZE = 200;

    private final AssetRepository assetRepository;
    private final TagRepository tagRepository;
    private final AssetContentVersionRepository contentVersions;
    private final BookFormatDownloadService formats;
    private final PlatformTransactionManager transactionManager;

    public record BatchTagRequest(
            List<String> ids,
            List<String> addTagIds,
            List<String> addTagNames,
            List<String> removeTagIds
    ) {}

    public record TagSuccessItem(UUID assetId, String title, int added, int removed) {}

    public record FailedItem(String assetId, String title, String reason, UUID jobId, UUID runId, boolean runCreated) {
        public FailedItem(String assetId, String title, String reason, UUID jobId, UUID runId) {
            this(assetId, title, reason, jobId, runId, runId != null);
        }
    }

    public record BatchTagResponse(
            int total,
            int succeededCount,
            int failedCount,
            List<TagSuccessItem> succeeded,
            List<FailedItem> failed
    ) {}

    public record BatchConvertRequest(List<String> ids, String format) {}

    public record ConvertSuccessItem(UUID assetId, String title, UUID versionId, UUID jobId, UUID runId, String status) {}

    public record BatchConvertResponse(
            int total,
            int succeededCount,
            int failedCount,
            int runCreatedCount,
            String format,
            List<ConvertSuccessItem> succeeded,
            List<FailedItem> failed
    ) {}

    public BatchTagResponse batchUpdateTags(BatchTagRequest request) {
        if (request == null || request.ids() == null || request.ids().isEmpty()) {
            throw new IllegalArgumentException("请选择至少一部作品");
        }
        List<String> distinctRawIds = request.ids().stream()
                .filter(Objects::nonNull).map(String::trim).filter(s -> !s.isEmpty()).distinct().toList();
        if (distinctRawIds.isEmpty()) {
            throw new IllegalArgumentException("请选择至少一部作品");
        }
        if (distinctRawIds.size() > MAX_BATCH_SIZE) {
            throw new IllegalArgumentException("单次批量标签最多处理 " + MAX_BATCH_SIZE + " 部作品");
        }

        List<UUID> addIds = parseUuids(request.addTagIds(), "addTagIds");
        List<UUID> removeIds = parseUuids(request.removeTagIds(), "removeTagIds");
        List<String> addNames = request.addTagNames() == null ? List.of() : request.addTagNames().stream()
                .filter(Objects::nonNull).map(String::trim).filter(s -> !s.isEmpty()).distinct().toList();
        if (addIds.isEmpty() && addNames.isEmpty() && removeIds.isEmpty()) {
            throw new IllegalArgumentException("请至少指定一个要添加或移除的标签");
        }
        for (String name : addNames) {
            if (name.length() > 64) {
                throw new IllegalArgumentException("标签名称长度不能超过 64 个字符");
            }
        }

        TransactionTemplate requiresNew = new TransactionTemplate(transactionManager);
        requiresNew.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);

        // 先在独立事务内解析/创建要添加的标签，确保所有成功作品复用同一标签实体
        List<UUID> resolvedAddTagIds = requiresNew.execute(status -> {
            Set<UUID> targetIds = new LinkedHashSet<>(addIds);
            for (UUID id : addIds) {
                if (!tagRepository.existsById(id)) {
                    throw new IllegalArgumentException("指定的标签不存在: " + id);
                }
            }
            for (String name : addNames) {
                Tag tag = tagRepository.findByName(name)
                        .orElseGet(() -> tagRepository.saveAndFlush(Tag.builder().name(name).build()));
                targetIds.add(tag.getId());
            }
            return List.copyOf(targetIds);
        });
        Set<UUID> removeIdSet = new LinkedHashSet<>(removeIds);

        List<TagSuccessItem> succeeded = new ArrayList<>();
        List<FailedItem> failed = new ArrayList<>();

        for (String rawId : distinctRawIds) {
            UUID assetId;
            try {
                assetId = UUID.fromString(rawId);
            } catch (IllegalArgumentException invalid) {
                failed.add(new FailedItem(rawId, null, "作品编号格式无效", null, null));
                continue;
            }
            try {
                TagSuccessItem item = requiresNew.execute(status -> {
                    Asset asset = assetRepository.findById(assetId).orElse(null);
                    if (asset == null) {
                        throw new NoSuchElementException("作品不存在或已被移除");
                    }
                    Set<UUID> currentIds = new LinkedHashSet<>();
                    for (Tag existing : asset.getTags()) {
                        currentIds.add(existing.getId());
                    }
                    int added = 0;
                    for (UUID addId : resolvedAddTagIds) {
                        if (currentIds.add(addId)) {
                            tagRepository.findById(addId).ifPresent(t -> asset.getTags().add(t));
                            added++;
                        }
                    }
                    int removed = 0;
                    if (!removeIdSet.isEmpty()) {
                        Iterator<Tag> it = asset.getTags().iterator();
                        while (it.hasNext()) {
                            if (removeIdSet.contains(it.next().getId())) {
                                it.remove();
                                removed++;
                            }
                        }
                    }
                    assetRepository.saveAndFlush(asset);
                    return new TagSuccessItem(asset.getId(), asset.getTitle(), added, removed);
                });
                succeeded.add(item);
            } catch (Exception ex) {
                failed.add(new FailedItem(rawId, null,
                        ex.getMessage() != null ? ex.getMessage() : "更新标签失败", null, null));
            }
        }

        return new BatchTagResponse(distinctRawIds.size(), succeeded.size(), failed.size(), succeeded, failed);
    }

    public BatchConvertResponse batchConvert(BatchConvertRequest request) {
        if (request == null || request.ids() == null || request.ids().isEmpty()) {
            throw new IllegalArgumentException("请选择至少一部作品");
        }
        String format = request.format() == null || request.format().isBlank()
                ? "EPUB" : request.format().trim().toUpperCase(Locale.ROOT);
        if (!"EPUB".equals(format)) {
            throw new IllegalArgumentException("当前批量转换仅支持 EPUB 格式");
        }
        List<String> distinctRawIds = request.ids().stream()
                .filter(Objects::nonNull).map(String::trim).filter(s -> !s.isEmpty()).distinct().toList();
        if (distinctRawIds.isEmpty()) {
            throw new IllegalArgumentException("请选择至少一部作品");
        }
        if (distinctRawIds.size() > MAX_BATCH_SIZE) {
            throw new IllegalArgumentException("单次批量转换最多处理 " + MAX_BATCH_SIZE + " 部作品");
        }

        List<ConvertSuccessItem> succeeded = new ArrayList<>();
        List<FailedItem> failed = new ArrayList<>();
        int runCreatedCount = 0;

        for (String rawId : distinctRawIds) {
            UUID assetId;
            try {
                assetId = UUID.fromString(rawId);
            } catch (IllegalArgumentException invalid) {
                failed.add(new FailedItem(rawId, null, "作品编号格式无效", null, null));
                continue;
            }
            Asset asset = assetRepository.findById(assetId).orElse(null);
            if (asset == null) {
                failed.add(new FailedItem(rawId, null, "作品不存在或已被移除", null, null));
                continue;
            }
            String title = asset.getTitle();
            if (!"BOOK".equalsIgnoreCase(asset.getMediaType())) {
                failed.add(new FailedItem(rawId, title, "仅图书作品支持批量转换为 EPUB", null, null));
                continue;
            }
            UUID versionId = resolveContentVersionId(asset);
            if (versionId == null) {
                failed.add(new FailedItem(rawId, title, "该作品没有可转换的正文版本", null, null));
                continue;
            }
            try {
                var result = formats.prepare(assetId, versionId, format);
                if (result.dispatchRequired()) runCreatedCount++;
                if (!formats.dispatchIfRequired(result)) {
                    failed.add(new FailedItem(rawId, title,
                            "转换任务已创建但暂未派发，请到整理记录重试",
                            result.jobId(), result.runId()));
                    continue;
                }
                succeeded.add(new ConvertSuccessItem(assetId, title, versionId,
                        result.jobId(), result.runId(), result.dispatchRequired() ? "QUEUED" : result.status()));
            } catch (ContentResourceException unavailable) {
                failed.add(new FailedItem(rawId, title, unavailable.getMessage(), null, null));
            } catch (IllegalArgumentException | IllegalStateException conflict) {
                failed.add(new FailedItem(rawId, title,
                        conflict.getMessage() != null ? conflict.getMessage() : "当前无法开始转换，请检查正文或已有处理记录",
                        null, null));
            } catch (Exception unexpected) {
                failed.add(new FailedItem(rawId, title, "启动转换失败，请稍后重试", null, null));
            }
        }

        return new BatchConvertResponse(distinctRawIds.size(), succeeded.size(), failed.size(), runCreatedCount, format, succeeded, failed);
    }

    private UUID resolveContentVersionId(Asset asset) {
        if (asset.getSelectedContentVersionId() != null
                && contentVersions.existsById(asset.getSelectedContentVersionId())) {
            return asset.getSelectedContentVersionId();
        }
        return contentVersions.findByAssetIdOrderByCreatedAtAsc(asset.getId()).stream()
                .map(AssetContentVersion::getId).findFirst().orElse(null);
    }

    private static List<UUID> parseUuids(List<String> raw, String fieldName) {
        if (raw == null || raw.isEmpty()) return List.of();
        List<UUID> out = new ArrayList<>(raw.size());
        for (String item : raw) {
            if (item == null || item.isBlank()) continue;
            try {
                out.add(UUID.fromString(item.trim()));
            } catch (IllegalArgumentException invalid) {
                throw new IllegalArgumentException(fieldName + " 包含非法 UUID 格式");
            }
        }
        return out.stream().distinct().toList();
    }
}
