package com.unifiedmedia.cms.service;

import com.unifiedmedia.cms.entity.*;
import com.unifiedmedia.cms.config.VfsUriConverter;
import com.unifiedmedia.cms.plugin.NodeRegistry;
import com.unifiedmedia.cms.repository.*;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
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
        var stream = taskRepository.findAllByOrderByCreatedAtDesc().stream();
        if (search != null && !search.isBlank()) {
            stream = stream.filter(t -> t.getFilePath() != null && t.getFilePath().contains(search));
        }
        if (status != null && !status.isBlank()) {
            stream = stream.filter(t -> status.equals(t.getStatus()));
        }
        var all = stream.toList();
        int total = all.size();
        int from = (page - 1) * size, to = Math.min(from + size, total);
        List<PipelineTask> pageItems = from < total ? all.subList(from, to) : List.of();

        // Batch-load asset summaries for the page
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
                assetRepository.findById(t.getAssetId()).ifPresent(asset -> {
                    Map<String, Object> assetSummary = new LinkedHashMap<>();
                    assetSummary.put("title", asset.getTitle());
                    assetSummary.put("coverUrl", vfsUriConverter.toProxyUrl(asset.getCoverUrl()));
                    assetSummary.put("mediaType", asset.getMediaType());
                    item.put("assetSummary", assetSummary);

                    // Authors
                    List<AssetCreator> acs = assetCreatorRepository.findByAssetId(t.getAssetId());
                    List<String> authors = new ArrayList<>();
                    for (AssetCreator ac : acs) {
                        if ("作者".equals(ac.getRole()) || ac.getRole() == null) {
                            creatorRepository.findById(ac.getCreatorId()).ifPresent(c -> authors.add(c.getName()));
                        }
                    }
                    if (!authors.isEmpty()) assetSummary.put("authors", String.join("、", authors));

                    // Rating
                    bookDetailRepository.findByAssetId(t.getAssetId()).ifPresent(bd -> {
                        if (bd.getRating() != null) assetSummary.put("rating", bd.getRating());
                        if (bd.getCompletionStatus() != null) assetSummary.put("completionStatus", bd.getCompletionStatus());
                        if (bd.getWordCount() != null) assetSummary.put("wordCount", bd.getWordCount());
                        if (bd.getLanguage() != null) assetSummary.put("language", bd.getLanguage());
                    });
                });
            }

            items.add(item);
        }

        return Map.of("items", items, "total", total, "page", page, "size", size);
    }

    public Map<String, Object> getTasksPaged(UUID jobId, int page, int size) {
        var all = taskRepository.findByJobIdOrderByCreatedAtAsc(jobId);
        int total = all.size();
        int from = (page - 1) * size;
        int to = Math.min(from + size, total);
        var nodeLabels = nodeRegistry.getNodeLabels();
        return Map.of("items", from < total ? all.subList(from, to) : List.of(),
                "total", total, "page", page, "size", size, "nodeLabels", nodeLabels);
    }

    public Map<String, Object> getTaskDetail(UUID taskId) {
        PipelineTask task = taskRepository.findById(taskId)
                .orElseThrow(() -> new IllegalArgumentException("PipelineTask not found: " + taskId));
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("task", task);

        if (task.getAssetId() != null) {
            assetRepository.findById(task.getAssetId()).ifPresent(asset -> {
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
                            cm.put("role", ac.getRole());
                            creators.add(cm);
                        }
                    }
                    if (!creators.isEmpty()) result.put("creators", creators);
                }
            });
        }

        // Tags & categories (via Asset @ManyToMany)
        if (task.getAssetId() != null) {
            Asset asset = assetRepository.findById(task.getAssetId()).orElse(null);
            if (asset != null) {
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
