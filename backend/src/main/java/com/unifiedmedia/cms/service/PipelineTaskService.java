package com.unifiedmedia.cms.service;

import com.unifiedmedia.cms.entity.*;
import com.unifiedmedia.cms.pipeline.core.CreatorRole;
import com.unifiedmedia.cms.config.VfsUriConverter;
import com.unifiedmedia.cms.plugin.NodeRegistry;
import com.unifiedmedia.cms.repository.*;
import jakarta.persistence.criteria.Predicate;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.*;
import java.util.stream.Collectors;

@Slf4j
@Service
@RequiredArgsConstructor
public class PipelineTaskService {

    private final PipelineTaskRepository taskRepository;
    private final PipelineTaskNodeLogRepository taskNodeLogRepository;
    private final AssetRepository assetRepository;
    private final AssetFileRepository assetFileRepository;
    private final BookDetailRepository bookDetailRepository;
    private final AssetCreatorRepository assetCreatorRepository;
    private final CreatorRepository creatorRepository;
    private final TagRepository tagRepository;
    private final CategoryRepository categoryRepository;
    private final ExternalIdRepository externalIdRepository;
    private final NodeRegistry nodeRegistry;
    private final VfsUriConverter vfsUriConverter;

    // ==================== 查询 ====================

    public Optional<PipelineTask> getTask(UUID id) {
        return taskRepository.findById(id);
    }

    public List<PipelineTaskNodeLog> getTaskNodeLogs(UUID taskId) {
        return taskNodeLogRepository.findByTaskIdOrderByStartTimeAsc(taskId);
    }

    public Map<String, Object> getAllTasksPaged(int page, int size, String search, String status) {
        Specification<PipelineTask> spec = (root, query, cb) -> {
            List<Predicate> predicates = new ArrayList<>();
            if (search != null && !search.isBlank()) {
                predicates.add(cb.like(root.get("filePath"), "%" + search + "%"));
            }
            if (status != null && !status.isBlank()) {
                predicates.add(cb.equal(root.get("status"), status));
            }
            return predicates.isEmpty() ? null : cb.and(predicates.toArray(new Predicate[0]));
        };

        Sort sortObj = Sort.by(Sort.Direction.DESC, "createdAt");
        int safePage = Math.max(page, 1);
        Page<PipelineTask> pageResult = taskRepository.findAll(spec, PageRequest.of(safePage - 1, size, sortObj));
        List<PipelineTask> pageItems = pageResult.getContent();

        // 批量预加载当前页的资产数据，避免循环内 N+1
        List<UUID> assetIds = pageItems.stream()
                .map(PipelineTask::getAssetId)
                .filter(Objects::nonNull)
                .distinct().toList();

        Map<UUID, Asset> assetMap = assetIds.isEmpty() ? Map.of()
                : assetRepository.findAllById(assetIds).stream()
                        .collect(Collectors.toMap(Asset::getId, a -> a));

        Map<UUID, List<AssetCreator>> creatorsByAsset = assetIds.isEmpty() ? Map.of()
                : assetCreatorRepository.findByAssetIdIn(assetIds).stream()
                        .collect(Collectors.groupingBy(AssetCreator::getAssetId));

        // 批量预加载 Creator 名称
        Set<UUID> creatorIds = creatorsByAsset.values().stream()
                .flatMap(List::stream)
                .map(AssetCreator::getCreatorId)
                .collect(Collectors.toSet());
        Map<UUID, String> creatorNameMap = creatorIds.isEmpty() ? Map.of()
                : creatorRepository.findAllById(creatorIds).stream()
                        .collect(Collectors.toMap(Creator::getId, Creator::getName));

        // 批量预加载 BookDetail
        Map<UUID, BookDetail> bdMap = assetIds.isEmpty() ? Map.of()
                : bookDetailRepository.findAllByAssetIdIn(assetIds).stream()
                        .collect(Collectors.toMap(BookDetail::getAssetId, bd -> bd));

        // 组装结果
        List<Map<String, Object>> items = new ArrayList<>();
        for (PipelineTask t : pageItems) {
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("id", t.getId());
            item.put("jobId", t.getJobId());
            item.put("filePath", t.getFilePath());
            item.put("assetId", t.getAssetId());
            item.put("status", t.getStatus());
            item.put("scrapeStatus", t.getScrapeStatus());
            item.put("lastCompletedNode", t.getLastCompletedNode());
            item.put("errorMessage", t.getErrorMessage());
            item.put("createdAt", t.getCreatedAt());
            item.put("updatedAt", t.getUpdatedAt());

            if (t.getAssetId() != null) {
                Asset asset = assetMap.get(t.getAssetId());
                if (asset != null) {
                    Map<String, Object> assetSummary = new LinkedHashMap<>();
                    assetSummary.put("title", asset.getTitle());
                    assetSummary.put("coverUrl", vfsUriConverter.toProxyUrl(asset.getCoverUrl()));
                    assetSummary.put("mediaType", asset.getMediaType());
                    item.put("assetSummary", assetSummary);

                    // Authors
                    List<AssetCreator> acs = creatorsByAsset.getOrDefault(t.getAssetId(), List.of());
                    List<String> authors = new ArrayList<>();
                    for (AssetCreator ac : acs) {
                        if (ac.getRole() == CreatorRole.AUTHOR) {
                            String name = creatorNameMap.get(ac.getCreatorId());
                            if (name != null) authors.add(name);
                        }
                    }
                    if (!authors.isEmpty()) assetSummary.put("authors", String.join("、", authors));

                    // BookDetail
                    BookDetail bd = bdMap.get(t.getAssetId());
                    if (bd != null) {
                        if (bd.getRating() != null) assetSummary.put("rating", bd.getRating());
                        if (bd.getCompletionStatus() != null) assetSummary.put("completionStatus", bd.getCompletionStatus());
                        if (bd.getWordCount() != null) assetSummary.put("wordCount", bd.getWordCount());
                        if (bd.getLanguage() != null) assetSummary.put("language", bd.getLanguage());
                    }
                }
            }

            items.add(item);
        }

        return Map.of("items", items, "total", pageResult.getTotalElements(), "page", page, "size", size);
    }

    public Map<String, Object> getTasksPaged(UUID jobId, int page, int size) {
        var all = taskRepository.findByJobIdOrderByCreatedAtAsc(jobId);
        int total = all.size();
        // page 从 1 开始，防御 page < 1 的情况
        int safePage = Math.max(page, 1);
        int from = (safePage - 1) * size;
        int to = Math.min(from + size, total);
        var nodeLabels = nodeRegistry.getNodeLabels();
        return Map.of("items", from < total ? all.subList(from, to) : List.of(),
                "total", total, "page", safePage, "size", size, "nodeLabels", nodeLabels);
    }

    public Map<String, Object> getTaskDetail(UUID taskId) {
        PipelineTask task = taskRepository.findById(taskId)
                .orElseThrow(() -> new IllegalArgumentException("PipelineTask not found: " + taskId));
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("task", task);

        Asset asset = task.getAssetId() != null
                ? assetRepository.findById(task.getAssetId()).orElse(null) : null;
        if (asset != null) {
            result.put("asset", asset);
            bookDetailRepository.findByAssetId(task.getAssetId()).ifPresent(bd -> result.put("bookDetail", bd));

            List<AssetCreator> acs = assetCreatorRepository.findByAssetId(task.getAssetId());
            if (!acs.isEmpty()) {
                List<UUID> creatorIds = acs.stream().map(AssetCreator::getCreatorId).distinct().toList();
                Map<UUID, Creator> creatorMap = creatorRepository.findAllById(creatorIds).stream()
                        .collect(Collectors.toMap(Creator::getId, c -> c));
                List<Map<String, Object>> creators = new ArrayList<>();
                for (AssetCreator ac : acs) {
                    Creator c = creatorMap.get(ac.getCreatorId());
                    if (c != null) {
                        Map<String, Object> cm = new LinkedHashMap<>();
                        cm.put("id", c.getId());
                        cm.put("name", c.getName());
                        cm.put("role", ac.getRole().name());
                        creators.add(cm);
                    }
                }
                if (!creators.isEmpty()) result.put("creators", creators);
            }

            // Tags & categories (via Asset @ManyToMany)
            if (!asset.getTags().isEmpty()) {
                List<Map<String, Object>> tags = asset.getTags().stream().map(t -> {
                    Map<String, Object> tm = new LinkedHashMap<>();
                    tm.put("id", t.getId());
                    tm.put("name", t.getName());
                    return tm;
                }).collect(Collectors.toList());
                result.put("tags", tags);
            }
            if (!asset.getCategories().isEmpty()) {
                List<Map<String, Object>> categories = asset.getCategories().stream().map(c -> {
                    Map<String, Object> cm = new LinkedHashMap<>();
                    cm.put("id", c.getId());
                    cm.put("name", c.getName());
                    cm.put("mediaType", c.getMediaType());
                    return cm;
                }).collect(Collectors.toList());
                result.put("categories", categories);
            }

            List<ExternalId> extIds = externalIdRepository.findByAssetId(task.getAssetId());
            if (!extIds.isEmpty()) {
                result.put("externalIds", extIds.stream().map(e -> {
                    Map<String, Object> m = new LinkedHashMap<>();
                    m.put("id", e.getId());
                    m.put("source", e.getSource());
                    m.put("identifier", e.getIdentifier());
                    return m;
                }).collect(Collectors.toList()));
            }
        }

        List<PipelineTaskNodeLog> logs = taskNodeLogRepository.findByTaskIdOrderByStartTimeAsc(taskId);
        result.put("nodeLogs", logs);

        return result;
    }

    // ==================== 删除 ====================

    @Transactional
    public void deleteTask(UUID taskId, boolean deleteAsset, boolean deleteSourceFiles) {
        PipelineTask task = taskRepository.findById(taskId)
                .orElseThrow(() -> new IllegalArgumentException("PipelineTask not found: " + taskId));

        taskNodeLogRepository.deleteByTaskId(taskId);

        if (task.getAssetId() != null) {
            if (deleteAsset) {
                assetCreatorRepository.deleteByAssetId(task.getAssetId());
                bookDetailRepository.findByAssetId(task.getAssetId())
                        .ifPresent(bookDetailRepository::delete);
                assetFileRepository.deleteByAssetId(task.getAssetId());
                assetRepository.deleteById(task.getAssetId());
                log.info("[PipelineTaskService] Deleted asset {} and related data", task.getAssetId());
            }
            if (deleteSourceFiles) {
                // Source file deletion requires storage node access — defer to caller or future implementation
                log.info("[PipelineTaskService] Source file deletion requested for task {} (not yet implemented)", taskId);
            }
        }

        taskRepository.delete(task);
        log.info("[PipelineTaskService] Deleted task {}", taskId);
    }
}
