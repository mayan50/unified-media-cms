package com.unifiedmedia.cms.service;

import com.unifiedmedia.cms.entity.*;
import com.unifiedmedia.cms.pipeline.core.CreatorRole;
import com.unifiedmedia.cms.config.VfsUriConverter;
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
    private final VfsUriConverter vfsUriConverter;
    private final AssetService assetService;
    private final com.unifiedmedia.cms.content.TaskMetadataStagingService taskMetadata;
    private final com.unifiedmedia.cms.content.TaskImageStagingService taskImages;
    private final com.unifiedmedia.cms.content.BookVersionMetadataService versionMetadata;
    private final PipelineRunRepository runRepository;
    private final AssetContentVersionRepository contentVersions;
    private final PipelineTaskWarningService warnings;

    private void populateFileNames(List<PipelineTask> tasks) {
        warnings.populate(tasks);
        var pendingIds=tasks.stream().filter(task->"PENDING_ARBITRATION".equals(task.getStatus())).map(PipelineTask::getId).toList();
        var pending=pendingIds.isEmpty()?Map.<UUID,List<PipelineTaskNodeLog>>of():taskNodeLogRepository.findByTaskIdInAndStatus(pendingIds,"PENDING_ARBITRATION").stream().collect(Collectors.groupingBy(PipelineTaskNodeLog::getTaskId));
        var ids=tasks.stream().map(PipelineTask::getContentVersionId).filter(Objects::nonNull).distinct().toList();
        Map<UUID,String> names=ids.isEmpty()?Map.of():contentVersions.findAllById(ids).stream()
                .collect(Collectors.toMap(AssetContentVersion::getId,AssetContentVersion::getLogicalName));
        for(var task:tasks) {
            var current=pending.getOrDefault(task.getId(),List.of()).stream().filter(log->Objects.equals(log.getTaskAttemptNo(),task.getCurrentAttemptNo())).toList();
            task.setPendingNodeLabel(current.size()==1?current.get(0).getNodeLabel():null);
            String name=task.getContentVersionId()==null?null:names.get(task.getContentVersionId());
            if(name==null&&task.getResultSummary()!=null&&task.getResultSummary().get("fileName") instanceof String observed&&!observed.isBlank()) {
                name=observed;
            }
            if(name==null&&task.getContentVersionSnapshot()!=null) {
                Object saved=task.getContentVersionSnapshot().get("deletedWorkTitle");
                if(saved instanceof String title&&!title.isBlank())name=title;
            }
            task.setDisplayFileName(name);
        }
        // Failed/queued inputs may not have a committed observation or saved version yet.
        // Their submission already froze the real filename; never query a remote directory here.
        var missing=tasks.stream().filter(task->task.getDisplayFileName()==null&&task.getRunId()!=null).toList();
        var runIds=missing.stream().map(PipelineTask::getRunId).distinct().toList();
        if(!runIds.isEmpty())for(var run:runRepository.findAllById(runIds)) {
            Object raw=run.getJobConfigsSnapshot()==null?null:run.getJobConfigsSnapshot().get(com.unifiedmedia.cms.product.SelectedOrganizerInputs.KEY);
            if(!(raw instanceof List<?> selected))continue;
            var frozenNames=new HashMap<String,String>();
            for(Object value:selected)if(value instanceof Map<?,?> item&&item.get("path") instanceof String path&&item.get("name") instanceof String name&&!name.isBlank())frozenNames.put(path,name);
            for(var task:missing)if(run.getId().equals(task.getRunId()))task.setDisplayFileName(frozenNames.get(task.getFilePath()));
        }
    }

    // ==================== 查询 ====================

    @Transactional(readOnly=true,isolation=org.springframework.transaction.annotation.Isolation.REPEATABLE_READ)
    public Optional<PipelineTask> getTask(UUID id) {
        var task=taskRepository.findById(id);
        task.ifPresent(value->populateFileNames(List.of(value)));
        return task;
    }

    public List<PipelineTaskNodeLog> getTaskNodeLogs(UUID taskId) {
        return taskNodeLogRepository.findByTaskIdOrderByStartTimeAsc(taskId);
    }

    @Transactional(readOnly = true,isolation=org.springframework.transaction.annotation.Isolation.REPEATABLE_READ)
    public Map<String, Object> getAllTasksPaged(int page, int size, String search, String status) {
        Specification<PipelineTask> spec = (root, query, cb) -> {
            List<Predicate> predicates = new ArrayList<>();
            if (search != null && !search.isBlank()) {
                predicates.add(cb.like(root.get("filePath"), "%" + search + "%"));
            }
            if (status != null && !status.isBlank()) {
                predicates.add(PipelineTaskWarningService.statusFilter(root,query,cb,status));
            }
            return predicates.isEmpty() ? null : cb.and(predicates.toArray(new Predicate[0]));
        };

        Sort sortObj = Sort.by(Sort.Direction.DESC, "createdAt");
        int safePage = Math.max(page, 1);
        Page<PipelineTask> pageResult = taskRepository.findAll(spec, PageRequest.of(safePage - 1, size, sortObj));
        List<PipelineTask> pageItems = pageResult.getContent();
        populateFileNames(pageItems);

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
            item.put("displayFileName", t.getDisplayFileName());
            item.put("assetId", t.getAssetId());
            item.put("status", t.getStatus());
            item.put("resumeQueued", com.unifiedmedia.cms.service.RunResumeHandover.awaitsResume(t));
            item.put("warning",t.getWarning());
            item.put("organizationOutcome",t.getOrganizationOutcome());
            item.put("scrapeStatus", t.getScrapeStatus());
            item.put("lastCompletedNode", t.getLastCompletedNode());
            item.put("pendingNodeLabel",t.getPendingNodeLabel());
            item.put("errorMessage", t.getErrorMessage());
            item.put("createdAt", t.getCreatedAt());
            item.put("updatedAt", t.getUpdatedAt());

            if(t.getAssetId()==null && t.getContentVersionSnapshot()!=null && t.getContentVersionSnapshot().get("deletedWorkSummary") instanceof Map<?,?> saved) {
                var summary=new LinkedHashMap<String,Object>();
                summary.put("title",saved.get("title"));summary.put("mediaType",saved.get("mediaType"));
                if(saved.get("authors") instanceof List<?> names) summary.put("authors",names.stream().filter(String.class::isInstance).map(String.class::cast).collect(Collectors.joining("、")));
                item.put("assetSummary",summary);item.put("workDeleted",true);
            }

            if (t.getAssetId() != null) {
                Asset asset = assetMap.get(t.getAssetId());
                if (asset != null) {
                    var selectedVersion="BOOK".equals(asset.getMediaType()) ? versionMetadata.selected(asset) : null;
                    var effectiveMetadata="BOOK".equals(asset.getMediaType()) ? versionMetadata.data(asset,selectedVersion) : null;
                    var display="BOOK".equals(asset.getMediaType()) ? versionMetadata.displayAsset(asset,selectedVersion) : asset;
                    Map<String, Object> assetSummary = new LinkedHashMap<>();
                    assetSummary.put("title", display.getTitle());
                    assetSummary.put("coverUrl", vfsUriConverter.toProxyUrl(display.getCoverUrl()));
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
                    if(effectiveMetadata!=null) authors=new ArrayList<>(effectiveMetadata.getAuthors());
                    if (!authors.isEmpty()) assetSummary.put("authors", String.join("、", authors));

                    // BookDetail
                    BookDetail bd = bdMap.get(t.getAssetId());
                    if("BOOK".equals(asset.getMediaType())) bd=versionMetadata.effectiveDetail(asset,bd,selectedVersion);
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
        return paginateTasks(all, page, size);
    }

    /** Run 维度分页任务查询（DEV-03：Run 是任务归属的权威维度） */
    public Map<String, Object> getRunTasksPaged(UUID runId, int page, int size) {
        return getRunTasksPaged(runId, page, size, null, null);
    }

    @Transactional(readOnly=true,isolation=org.springframework.transaction.annotation.Isolation.REPEATABLE_READ)
    public Map<String, Object> getRunTasksPaged(UUID runId, int page, int size, String search, String status) {
        String term = search == null ? "" : search.trim().toLowerCase(Locale.ROOT);
        String state = status == null ? "" : status.trim();
        Specification<PipelineTask> filter = (root, query, cb) -> {
            var conditions = new ArrayList<Predicate>();
            conditions.add(cb.equal(root.get("runId"), runId));
            if (!term.isEmpty()) {
                String literal = term.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_");
                conditions.add(cb.like(cb.lower(root.get("filePath")), "%" + literal + "%", '\\'));
            }
            if (!state.isEmpty()) conditions.add(PipelineTaskWarningService.statusFilter(root,query,cb,state));
            return cb.and(conditions.toArray(new Predicate[0]));
        };
        int safePage = Math.max(page, 1), safeSize = Math.max(1, Math.min(size, 500));
        var result = taskRepository.findAll(filter, PageRequest.of(safePage - 1, safeSize, Sort.by("createdAt", "id")));
        populateFileNames(result.getContent());
        return Map.of("items", result.getContent(), "total", result.getTotalElements(), "page", safePage,
                "size", safeSize);
    }

    private Map<String, Object> paginateTasks(List<PipelineTask> all, int page, int size) {
        int total = all.size();
        // page 从 1 开始，防御 page < 1 的情况
        int safePage = Math.max(page, 1);
        int from = (safePage - 1) * size;
        int to = Math.min(from + size, total);
        return Map.of("items", from < total ? all.subList(from, to) : List.of(),
                "total", total, "page", safePage, "size", size);
    }

    @Transactional(readOnly = true,isolation=org.springframework.transaction.annotation.Isolation.REPEATABLE_READ)
    public Map<String, Object> getTaskDetail(UUID taskId) {
        PipelineTask task = taskRepository.findById(taskId)
                .orElseThrow(() -> new IllegalArgumentException("PipelineTask not found: " + taskId));
        Map<String, Object> result = new LinkedHashMap<>();
        populateFileNames(List.of(task));
        result.put("task", task);
        if(task.getAssetId()==null && task.getContentVersionSnapshot()!=null && task.getContentVersionSnapshot().get("deletedWorkSummary") instanceof Map<?,?> saved) {
            result.put("historicalSummary",saved);
            if(saved.get("authors") instanceof List<?> names) result.put("creators",names.stream().filter(String.class::isInstance).map(name->Map.of("name",name,"role","AUTHOR","id","history:"+name)).toList());
        }

        Asset asset = task.getAssetId() != null
                ? assetRepository.findById(task.getAssetId()).orElse(null) : null;
        if (asset != null) {
            // Both existing editing entrances consume the same selected-version projection.
            if(task.getContentVersionSnapshot()!=null && task.getContentVersionId()==null) {
                result.put("contentVersionUnavailable",true);
            } else if(taskMetadata.needed(task,asset)) {
                result.putAll(taskMetadata.describe(task,asset));
            } else {
            var detail=assetService.getAssetDetail(asset.getId(),task.getContentVersionId());
            result.put("contentVersionId",detail.getContentVersionId());
            result.put("contentVersionRevision",detail.getContentVersionRevision());
            result.put("asset",detail.getAsset());
            if (task.getContentVersionId() != null && List.of("SUCCESS", "WARN").contains(task.getStatus())) {
                result.put("versionFiles", detail.getFiles().stream()
                        .filter(file -> task.getContentVersionId().equals(file.getContentVersionId())).toList());
            }
            if (detail.getBookDetail()!=null) result.put("bookDetail",detail.getBookDetail());
            result.put("creators",detail.getCreators());
            result.put("tags",detail.getTags());
            result.put("categories",detail.getCategories());
            result.put("externalIds",detail.getExternalIds());
            }
        }

        List<PipelineTaskNodeLog> logs = task.getOrganizationOutcome() == null
                ? taskNodeLogRepository.findByTaskIdOrderByStartTimeAsc(taskId) : List.of();
        result.put("nodeLogs", logs);
        return result;
    }

    // ==================== 删除 ====================

    @Transactional
    public void deleteTask(UUID taskId, boolean deleteAsset, boolean deleteSourceFiles) {
        if(deleteAsset || deleteSourceFiles)
            throw new org.springframework.web.server.ResponseStatusException(org.springframework.http.HttpStatus.BAD_REQUEST,
                    "删除成果或原件请先确认关联范围");
        var location=taskRepository.findRunJobLocatorById(taskId)
                .orElseThrow(()->new IllegalArgumentException("任务记录不存在"));
        runRepository.lockJobForUpdate(location.getJobId()).orElseThrow(()->new IllegalArgumentException("处理配置不存在"));
        var run=runRepository.lockById(location.getRunId()).orElseThrow(()->new IllegalArgumentException("运行记录不存在"));
        PipelineTask task = taskRepository.lockById(taskId)
                .orElseThrow(() -> new IllegalArgumentException("PipelineTask not found: " + taskId));
        if(!location.getRunId().equals(task.getRunId()) || run.getStatus()==null
                || com.unifiedmedia.cms.entity.PipelineRunStatus.isActive(run.getStatus().name())
                || java.util.Set.of("PENDING","QUEUED","RUNNING").contains(task.getStatus()))
            throw new org.springframework.web.server.ResponseStatusException(org.springframework.http.HttpStatus.CONFLICT,"当前处理尚未结束，不能删除");

        taskNodeLogRepository.deleteByTaskId(taskId);
        taskImages.release(taskId);

        taskRepository.delete(task);
        log.info("[PipelineTaskService] Deleted task {}", taskId);
    }
}
