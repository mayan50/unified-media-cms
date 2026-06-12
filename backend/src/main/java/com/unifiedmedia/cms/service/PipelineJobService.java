package com.unifiedmedia.cms.service;

import com.unifiedmedia.cms.entity.*;
import com.unifiedmedia.cms.pipeline.core.*;
import com.unifiedmedia.cms.pipeline.engine.PipelineFileTaskLifecycleManager;
import com.unifiedmedia.cms.pipeline.engine.PipelineGraphParser;
import com.unifiedmedia.cms.pipeline.engine.JobSourceScanner;
import com.unifiedmedia.cms.pipeline.sniffer.TikaMediaFormatSniffer;
import com.unifiedmedia.cms.pipeline.storage.StorageAdapterRegistry;
import com.unifiedmedia.cms.plugin.NodeRegistry;
import com.unifiedmedia.cms.pipeline.payload.PipelineKeys;
import com.unifiedmedia.cms.pipeline.spi.PipelineEventListener;
import com.unifiedmedia.cms.repository.*;
import jakarta.persistence.criteria.Predicate;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.scheduling.annotation.Async;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

import java.io.File;
import java.util.*;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executor;

@Slf4j
@Service
@RequiredArgsConstructor
public class PipelineJobService {

    private final NodeRegistry nodeRegistry;
    private final PipelineJobRepository jobRepository;
    private final PipelineTaskRepository taskRepository;
    private final TemplateRepository templateRepository;
    private final PipelineTaskNodeLogRepository taskNodeLogRepository;
    private final List<PipelineEventListener> eventListeners;

    private final PipelineFileTaskLifecycleManager fileTaskLifecycleManager;
    private final Executor pipelineTaskExecutor;
    private final TransactionTemplate transactionTemplate;
    private final PipelineGraphParser graphParser;
    private final JobSourceScanner sourceScanner;
    private final StorageNodeRepository storageNodeRepository;
    private final AssetFileRepository assetFileRepository;
    private final TikaMediaFormatSniffer formatSniffer;
    private final StorageAdapterRegistry storageAdapterRegistry;

    private final Map<String, PipelineNode> nodeMap = new ConcurrentHashMap<>();
    private final Map<UUID, PipelineGraphParser.DagResult> graphCache = new ConcurrentHashMap<>();

    private Map<String, PipelineNode> getNodeMap() {
        if (nodeMap.isEmpty() || nodeMap.size() != nodeRegistry.getNodes().size()) {
            nodeMap.clear();
            for (PipelineNode n : nodeRegistry.getNodes()) nodeMap.put(NodeMetaReader.getNodeName(n), n);
        }
        return nodeMap;
    }

    // ==================== 提交作业 ====================

    @Transactional
    public PipelineJob submitJob(String name, UUID templateId, Map<String, Object> inputPath, Map<String, Object> outputPath, String sourceFileAction) {
        String jobName = (name != null && !name.isBlank()) ? name.trim() : ("Job-" + System.currentTimeMillis());
        if (jobRepository.existsByName(jobName)) throw new IllegalArgumentException("名称已存在: " + jobName);

        Template t = (templateId != null) ? templateRepository.findById(templateId).orElseThrow()
                : templateRepository.findByIsDefaultTrue().orElseThrow(() -> new IllegalArgumentException("没有默认模板"));
        Map<String, Object> graph = t.getGraphPayload();
        if (graph == null || graph.isEmpty()) throw new IllegalArgumentException("模板无 graph_payload");
        graphParser.parseAndValidate(graph); // 提交时强制校验，防死循环恶意发包

        PipelineJob job = PipelineJob.builder().name(jobName).templateId(t.getId()).status(PipelineTaskStatus.PENDING.name()).executionGraph(graph).build();
        if (inputPath != null && !inputPath.isEmpty()) {
            Object sid = inputPath.getOrDefault("storageNodeId", inputPath.get("storage_node_id"));
            if (sid != null && !sid.toString().isBlank()) job.setInputStorageNodeId(UUID.fromString(sid.toString()));
            Object p = inputPath.get("path"); if (p != null) job.setInputPathText(p.toString());
        }
        if (outputPath != null && !outputPath.isEmpty()) {
            Object sid = outputPath.getOrDefault("storageNodeId", outputPath.get("storage_node_id"));
            if (sid != null && !sid.toString().isBlank()) job.setOutputStorageNodeId(UUID.fromString(sid.toString()));
            Object p = outputPath.get("path"); if (p != null) job.setOutputPathText(p.toString());
        }
        // 源文件处理方式
        if (sourceFileAction != null && !sourceFileAction.isBlank()) {
            job.setSourceFileAction(sourceFileAction.toUpperCase(Locale.ROOT));
        } else {
            job.setSourceFileAction("NONE");
        }
        return jobRepository.save(job);
    }

    // ==================== 作业操作 ====================

    @Async
    public void startJob(UUID jobId) {
        // 毫秒级编程式事务：只包裹删除，用完立刻归还连接
        transactionTemplate.executeWithoutResult(tx -> {
            List<PipelineTask> oldTasks = taskRepository.findByJobIdOrderByCreatedAtAsc(jobId);
            List<UUID> oldTaskIds = oldTasks.stream().map(PipelineTask::getId).toList();
            if (!oldTaskIds.isEmpty()) taskNodeLogRepository.deleteByTaskIdIn(oldTaskIds);
            taskRepository.deleteByJobId(jobId);
        });
        // 无事务环境，安全执行并发分发与 join 等待
        executeJob(jobId);
    }

    @Async
    public void continueJob(UUID jobId) {
        executeJob(jobId);
    }

    @Async
    public void retryTask(UUID taskId) {
        PipelineTask ft = taskRepository.findById(taskId).orElseThrow();
        PipelineJob job = jobRepository.findById(ft.getJobId()).orElseThrow();

        // 1. 前置清理：删除旧日志 + 广播清空事件
        taskNodeLogRepository.deleteByTaskId(taskId);
        for (var listener : eventListeners) {
            listener.onNodeLogsCleared(taskId, job.getId());
        }

        // 2. 校验文件路径
        if (ft.getFilePath() == null) {
            ft.setStatus(PipelineTaskStatus.FAILED.name());
            ft.setErrorMessage("File path missing, cannot retry");
            taskRepository.save(ft);
            for (var listener : eventListeners) {
                listener.onTaskStatusChanged(taskId, job.getId(), PipelineTaskStatus.FAILED.name(), "文件路径缺失");
            }
            return;
        }

        File file = new File(ft.getFilePath());
        if (!file.exists()) {
            ft.setStatus(PipelineTaskStatus.FAILED.name());
            ft.setErrorMessage("文件不存在: " + ft.getFilePath());
            taskRepository.save(ft);
            for (var listener : eventListeners) {
                listener.onTaskStatusChanged(taskId, job.getId(), PipelineTaskStatus.FAILED.name(), "文件不存在: " + ft.getFilePath());
            }
            return;
        }

        // 3. 构建 VfsFile — 优先从 AssetFile 恢复，否则重新检测格式
        VfsFile candidate = buildVfsFileForRetry(ft, job, file);

        // 4. 解析执行图
        PipelineGraphParser.DagResult parsed = getOrParseGraph(job.getId(), job.getExecutionGraph());
        if (parsed == null || parsed.nodes().isEmpty()) {
            ft.setStatus(PipelineTaskStatus.FAILED.name());
            ft.setErrorMessage("执行图为空");
            taskRepository.save(ft);
            for (var listener : eventListeners) {
                listener.onTaskStatusChanged(taskId, job.getId(), PipelineTaskStatus.FAILED.name(), "执行图为空");
            }
            return;
        }

        // 5. 提取全局配置
        Map<String, Object> globalConfigs = extractGlobalConfigs(job);
        Map<String, PipelineNode> nm = new HashMap<>(getNodeMap());

        // 6. 委托 PipelineFileTaskLifecycleManager 执行
        try {
            fileTaskLifecycleManager.executeFilePipeline(job.getId(), candidate, globalConfigs, parsed.nodes(), parsed.sorted(), nm);
            log.info("[PipelineJob] retry task {} completed for file: {}", taskId, ft.getFilePath());
        } catch (Exception e) {
            log.error("[PipelineJob] retry task {} failed: {}", taskId, e.getMessage());
        }
    }

    @Transactional
    public void resetJob(UUID jobId) {
        List<PipelineTask> oldTasks = taskRepository.findByJobIdOrderByCreatedAtAsc(jobId);
        List<UUID> oldTaskIds = oldTasks.stream().map(PipelineTask::getId).toList();
        if (!oldTaskIds.isEmpty()) taskNodeLogRepository.deleteByTaskIdIn(oldTaskIds);
        taskRepository.deleteByJobId(jobId);
        PipelineJob j = jobRepository.findById(jobId).orElseThrow();
        j.setStatus(PipelineTaskStatus.PENDING.name()); jobRepository.save(j);
    }

    @Transactional
    public void stopJob(UUID jobId) {
        PipelineJob j = jobRepository.findById(jobId).orElseThrow();
        if (!PipelineTaskStatus.RUNNING.name().equals(j.getStatus())) throw new IllegalStateException("作业未在运行");
        j.setStatus(PipelineTaskStatus.FAILED.name()); jobRepository.save(j);
    }

    @Transactional
    public void updateJob(UUID jobId, Map<String, Object> body) {
        PipelineJob j = jobRepository.findById(jobId).orElseThrow();
        if (PipelineTaskStatus.RUNNING.name().equals(j.getStatus())) throw new IllegalStateException("运行中不可编辑");

        if (body.containsKey("name")) {
            String nn = ((String) body.get("name")).trim();
            if (jobRepository.existsByNameAndIdNot(nn, jobId)) throw new IllegalArgumentException("名称已存在");
            j.setName(nn);
        }
        if (body.containsKey("inputPathText")) j.setInputPathText((String) body.get("inputPathText"));
        if (body.containsKey("outputPathText")) j.setOutputPathText((String) body.get("outputPathText"));
        if (body.containsKey("inputStorageNodeId")) {
            Object sid = body.get("inputStorageNodeId");
            j.setInputStorageNodeId(sid != null && !sid.toString().isBlank() ? UUID.fromString(sid.toString()) : null);
        }
        if (body.containsKey("outputStorageNodeId")) {
            Object sid = body.get("outputStorageNodeId");
            j.setOutputStorageNodeId(sid != null && !sid.toString().isBlank() ? UUID.fromString(sid.toString()) : null);
        }
        jobRepository.save(j);
    }

    @Transactional
    public void deleteJob(UUID jobId, boolean deleteAssets, boolean deleteSourceFiles) {
        PipelineJob j = jobRepository.findById(jobId).orElseThrow();
        if (PipelineTaskStatus.RUNNING.name().equals(j.getStatus())) throw new IllegalStateException("运行中不可删除");
        List<PipelineTask> oldTasks = taskRepository.findByJobIdOrderByCreatedAtAsc(jobId);
        List<UUID> oldTaskIds = oldTasks.stream().map(PipelineTask::getId).toList();
        if (!oldTaskIds.isEmpty()) taskNodeLogRepository.deleteByTaskIdIn(oldTaskIds);
        taskRepository.deleteByJobId(jobId);
        jobRepository.delete(j);
    }

    // ==================== 执行引擎 ====================

    private void executeJob(UUID jobId) {
        PipelineJob job = jobRepository.findById(jobId).orElseThrow();
        job.setStatus(PipelineTaskStatus.RUNNING.name());
        jobRepository.save(job);

        PipelineGraphParser.DagResult parsed = getOrParseGraph(jobId, job.getExecutionGraph());
        if (parsed == null || parsed.nodes().isEmpty()) {
            job.setStatus(PipelineTaskStatus.FAILED.name());
            job.setErrorMessage("执行图解析失败或为空");
            jobRepository.save(job);
            return;
        }

        // 使用 JobSourceScanner 扫描源文件
        List<VfsFile> files = scanSourceFiles(job);
        if (files.isEmpty()) {
            job.setStatus(PipelineTaskStatus.FAILED.name());
            job.setErrorMessage("源目录未发现任何有效媒体文件");
            jobRepository.save(job);
            return;
        }

        Map<String, Object> globalConfigs = extractGlobalConfigs(job);
        Map<String, PipelineNode> nm = new HashMap<>(getNodeMap());

        List<CompletableFuture<Void>> futures = new ArrayList<>();
        for (VfsFile file : files) {
            futures.add(CompletableFuture.runAsync(() -> fileTaskLifecycleManager.executeFilePipeline(jobId, file, globalConfigs, parsed.nodes(), parsed.sorted(), nm), pipelineTaskExecutor));
        }

        try {
            CompletableFuture.allOf(futures.toArray(new CompletableFuture[0])).join();
            job.setStatus(PipelineTaskStatus.SUCCESS.name());
            jobRepository.save(job);
            log.info("[PipelineJob] {} completed", jobId);
        } catch (Exception e) {
            log.error("[PipelineJob] {} failed: {}", jobId, e.getMessage(), e);
            job.setStatus(PipelineTaskStatus.FAILED.name());
            job.setErrorMessage("流水线执行异常: " + e.getMessage());
            jobRepository.save(job);
        }
    }

    private List<VfsFile> scanSourceFiles(PipelineJob job) {
        String path = job.getInputPathText();
        UUID sid = job.getInputStorageNodeId();
        if (path == null || sid == null) return List.of();

        StorageNode node = storageNodeRepository.findById(sid).orElse(null);
        if (node == null) return List.of();

        return sourceScanner.scanFiles(node, path);
    }

    // ==================== 工具方法 ====================

    private Map<String, Object> extractGlobalConfigs(PipelineJob job) {
        Map<String, Object> globalConfigs = new LinkedHashMap<>();
        if (job.getOutputPathText() != null) {
            globalConfigs.put("targetPath", Map.of("storage_node_id",
                    job.getOutputStorageNodeId() != null ? job.getOutputStorageNodeId().toString() : "",
                    "path", job.getOutputPathText()));
        }
        if (job.getInputStorageNodeId() != null) globalConfigs.put("storageNodeId", job.getInputStorageNodeId());
        if (job.getInputPathText() != null) globalConfigs.put("sourceDirectory", job.getInputPathText());
        // 源文件处理方式
        globalConfigs.put("sourceFileAction", job.getSourceFileAction() != null ? job.getSourceFileAction() : "NONE");
        return globalConfigs;
    }

    // ==================== 图算法（委托 PipelineGraphParser）====================

    private static final int GRAPH_CACHE_MAX_SIZE = 64;

    private PipelineGraphParser.DagResult getOrParseGraph(UUID jobId, Map<String, Object> graph) {
        // 简易 LRU：超过上限时清空缓存（图结构通常相同，清空后重新填充不影响性能）
        if (graphCache.size() >= GRAPH_CACHE_MAX_SIZE) {
            graphCache.clear();
        }
        return graphCache.computeIfAbsent(jobId, id -> graphParser.parseAndValidate(graph));
    }

    // ==================== 重试时构建 VfsFile ====================

    /**
     * 重试时构建 VfsFile：优先从 AssetFile 表恢复（首次跑完的情况），
     * 如果 AssetFile 不存在（中间挂了没走到 ArchiveNode），则重新检测格式。
     */
    private VfsFile buildVfsFileForRetry(PipelineTask ft, PipelineJob job, File file) {
        // 1. 尝试从 AssetFile 恢复
        if (ft.getAssetId() != null) {
            List<AssetFile> existingFiles = assetFileRepository.findByAssetId(ft.getAssetId());
            // 找原始文件（非 EPUB）
            for (AssetFile af : existingFiles) {
                if (!"EPUB".equals(af.getMediaFormat())) {
                    return VfsFile.builder()
                            .remotePath(af.getRemotePath())
                            .localPath(af.getRemotePath())
                            .fileName(af.getFileName())
                            .providerType(StorageProviderType.LOCAL.name())
                            .storageNodeId(af.getStorageNodeId())
                            .format(MediaFormat.fromExtension(af.getMediaFormat()))
                            .mimeType(af.getMimeType())
                            .build();
                }
            }
        }

        // 2. AssetFile 不存在 → 用 TikaMediaFormatSniffer 重新检测
        VfsFile candidate = VfsFile.builder()
                .remotePath(ft.getFilePath())
                .localPath(ft.getFilePath())
                .fileName(file.getName())
                .providerType(StorageProviderType.LOCAL.name())
                .storageNodeId(job.getInputStorageNodeId())
                .build();

        // 用 sniffer 检测 MIME → 再转 MediaFormat（与首次扫描逻辑一致）
        String mime;
        try {
            StorageAdapter adapter = storageAdapterRegistry.getAdapter(StorageProviderType.LOCAL.name());
            mime = formatSniffer.probeMimeType(candidate, adapter);
        } catch (Exception e) {
            mime = null;
        }
        candidate.setMimeType(mime != null ? mime : "application/octet-stream");
        candidate.setFormat(mime != null ? MediaFormat.fromMimeType(mime) : extractFormatFromPath(ft.getFilePath()));
        return candidate;
    }

    /** 从文件路径提取扩展名再转 MediaFormat */
    private MediaFormat extractFormatFromPath(String path) {
        if (path == null || !path.contains(".")) return MediaFormat.UNKNOWN;
        String ext = path.substring(path.lastIndexOf('.') + 1);
        return MediaFormat.fromExtension(ext);
    }

    // ==================== 查询 ====================

    public Map<String, Object> getJobsPaged(int page, int size, String search, String status, String sort) {
        Specification<PipelineJob> spec = (root, query, cb) -> {
            List<Predicate> predicates = new ArrayList<>();
            if (search != null && !search.isBlank()) {
                predicates.add(cb.like(root.get("name"), "%" + search + "%"));
            }
            if (status != null && !status.isBlank()) {
                predicates.add(cb.equal(root.get("status"), status));
            }
            return predicates.isEmpty() ? null : cb.and(predicates.toArray(new Predicate[0]));
        };

        Sort sortObj = Sort.by(Sort.Direction.DESC, "createdAt");
        int safePage = Math.max(page, 1);
        Page<PipelineJob> pageResult = jobRepository.findAll(spec, PageRequest.of(safePage - 1, size, sortObj));

        return Map.of("items", pageResult.getContent(), "total", pageResult.getTotalElements(),
                "page", page, "size", size);
    }

    public Map<String, Object> getPendingCount() {
        long failed = jobRepository.countByStatus(PipelineTaskStatus.FAILED.name());
        long pending = jobRepository.countByStatusIn(List.of(PipelineTaskStatus.PENDING.name(), PipelineTaskStatus.QUEUED.name()));
        return Map.of("failed", failed, "pending", pending, "total", failed + pending);
    }

    public Optional<PipelineJob> getJob(UUID id) { return jobRepository.findById(id); }
    public List<PipelineNode> getAvailableNodes() { return List.copyOf(nodeRegistry.getNodes()); }
}
