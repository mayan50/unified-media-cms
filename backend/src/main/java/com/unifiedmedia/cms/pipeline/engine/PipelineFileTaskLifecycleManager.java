package com.unifiedmedia.cms.pipeline.engine;

import com.unifiedmedia.cms.entity.PipelineJob;
import com.unifiedmedia.cms.entity.PipelineTask;
import com.unifiedmedia.cms.entity.StorageNode;
import com.unifiedmedia.cms.pipeline.core.*;
import com.unifiedmedia.cms.pipeline.core.annotation.NodeDef;
import com.unifiedmedia.cms.pipeline.executor.VfsSaveExecutor;
import com.unifiedmedia.cms.pipeline.mapper.AssetDraftMapper;
import com.unifiedmedia.cms.pipeline.mapper.MediaDetailDraftMapper;
import com.unifiedmedia.cms.pipeline.orchestrator.PipelineOrchestrator;
import com.unifiedmedia.cms.pipeline.payload.NodeExecutionResult;
import com.unifiedmedia.cms.plugin.NodeRegistry;
import com.unifiedmedia.cms.pipeline.core.StorageAdapter;
import com.unifiedmedia.cms.pipeline.spi.PipelineEventListener;
import com.unifiedmedia.cms.pipeline.storage.StorageAdapterRegistry;
import com.unifiedmedia.cms.repository.PipelineJobRepository;
import com.unifiedmedia.cms.repository.BookDetailRepository;
import com.unifiedmedia.cms.repository.PipelineTaskRepository;
import com.unifiedmedia.cms.repository.StorageNodeRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.annotation.Async;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

import java.nio.file.Path;
import java.util.*;

/**
 * 单文件任务生命周期管理器 — 纯壳子。
 * <p>
 * 职责：构建上下文 → 写日志 → 组装执行计划 → 调 Orchestrator。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class PipelineFileTaskLifecycleManager {

    private final PipelineTaskContextFactory contextFactory;
    private final PipelineTaskLogManager logManager;
    private final PipelineOrchestrator orchestrator;
    private final VfsSaveExecutor vfsSaveExecutor;
    private final PipelineGraphParser graphParser;
    private final NodeRegistry nodeRegistry;
    private final PipelineTaskRepository taskRepository;
    private final PipelineJobRepository batchJobRepository;
    private final AssetDraftMapper assetDraftMapper;
    private final MediaDetailDraftMapper mediaDetailDraftMapper;
    private final BookDetailRepository bookDetailRepository;
    private final TransactionTemplate txTemplate;
    private final StorageAdapterRegistry storageAdapterRegistry;
    private final StorageNodeRepository storageNodeRepository;
    private final List<PipelineEventListener> eventListeners;

    public void executeFilePipeline(UUID jobId, VfsFile file, Map<String, Object> globalConfigs,
                                     List<Map<String, Object>> graphNodes, List<String> sortedNodeIds,
                                     Map<String, PipelineNode> nodeMap) {
        log.info("[LifecycleManager] Processing file: {} (localPath={}, providerType={})",
                file.getFileName(), file.getLocalPath(), file.getProviderType());
        PipelineTaskContext ctx = null;
        try {
            // ★ 关键前置步骤：将远端文件下载到本地沙盒
            ensureFileDownloaded(file);

            // ★ 计算内容指纹（MD5），供入库去重使用
            computeContentHash(file);

            ctx = contextFactory.buildContext(jobId, file, globalConfigs);
            logManager.saveStartLog(ctx.getTaskId(), jobId, ctx, "系统前置检查完成，源文件已就绪");

            List<PipelineNode> plan = buildExecutionPlan(graphNodes, sortedNodeIds, nodeMap);
            // 实时回调：每完成一个节点就写数据库 + 推送 WS，前端可实时看到进度
            final PipelineTaskContext ctxRef = ctx;
            java.util.function.Consumer<NodeExecutionResult> onNodeCompleted = result ->
                    logManager.saveSingleNodeResult(jobId, ctxRef, result);
            List<NodeExecutionResult> results = orchestrator.run(plan, graphNodes, sortedNodeIds, nodeMap, ctx, onNodeCompleted);

            // 执行落盘指令（如果有）
            vfsSaveExecutor.executeAll(ctx);

            logManager.saveFinalStatus(jobId, ctx);
        } catch (Exception e) {
            log.error("[LifecycleManager] PipelineTask failed for file: {}", file.getFileName(), e);
            if (ctx != null) {
                logManager.saveFailLog(ctx.getTaskId(), e.getMessage());
            } else {
                // 文件下载失败等场景：ctx 尚未创建，通过 filePath 查找 Task 并更新状态 + 推送 WS 通知
                String remotePath = file.getRemotePath();
                if (remotePath != null) {
                    taskRepository.findByJobIdAndFilePath(jobId, remotePath).ifPresent(t -> {
                        t.setStatus(PipelineTaskStatus.FAILED.name());
                        t.setErrorMessage(e.getMessage());
                        taskRepository.save(t);
                        // 触发 WS 事件通知
                        for (var listener : eventListeners) {
                            listener.onTaskStatusChanged(t.getId(), jobId, PipelineTaskStatus.FAILED.name(), e.getMessage());
                        }
                    });
                }
            }
        } finally {
            // 清理沙盒
            if (ctx != null) cleanSandbox(ctx);
        }
    }

    /**
     * 恢复暂停的任务 — 从 Task/Job 恢复上下文，调用 Orchestrator.resume()。
     * <p>
     * 流程：
     * 1. 查询 Task，获取 jobId、filePath、lastCompletedNode、manualOverride
     * 2. 从 Job 获取 executionGraph，解析 DAG
     * 3. 从 Asset 重建 PipelineTaskContext，标记 dataSource=MANUAL
     * 4. 调用 orchestrator.resume()
     * 5. 写日志、更新状态
     */
    @Async
    public void resumeTask(UUID taskId) {
        log.info("[LifecycleManager] Resuming task: {}", taskId);

        PipelineTask task = taskRepository.findById(taskId).orElse(null);
        if (task == null) {
            log.error("[LifecycleManager] PipelineTask not found: {}", taskId);
            return;
        }

        UUID jobId = task.getJobId();
        PipelineJob job = batchJobRepository.findById(jobId).orElse(null);
        if (job == null) {
            log.error("[LifecycleManager] Job not found: {}", jobId);
            return;
        }

        // Parse execution graph
        Map<String, Object> graph = job.getExecutionGraph();
        if (graph == null || graph.isEmpty()) {
            log.error("[LifecycleManager] Execution graph is empty for job {}", jobId);
            return;
        }

        PipelineGraphParser.DagResult parsed;
        try {
            parsed = graphParser.parseAndValidate(graph);
        } catch (Exception e) {
            log.error("[LifecycleManager] Failed to parse execution graph for job {}", jobId, e);
            return;
        }

        // Build nodeMap from registry
        Map<String, PipelineNode> nodeMap = new HashMap<>();
        for (PipelineNode n : nodeRegistry.getNodes()) {
            nodeMap.put(NodeMetaReader.getNodeName(n), n);
        }

        // Build execution plan
        List<PipelineNode> plan = buildExecutionPlan(parsed.nodes(), parsed.sorted(), nodeMap);

        // Rebuild context from existing Asset
        PipelineTaskContext ctx;
        try {
            ctx = txTemplate.execute(status -> {
                PipelineTaskContext c = contextFactory.buildContextForResume(task, job);
                return c;
            });
        } catch (Exception e) {
            log.error("[LifecycleManager] Failed to rebuild context for task {}", taskId, e);
            return;
        }

        if (ctx == null) {
            log.error("[LifecycleManager] Context is null for task {}", taskId);
            return;
        }

        // 确保远端文件已下载到本地沙盒（与 executeFilePipeline 一致）
        VfsFile targetFile = PipelineTaskContext.getTarget(ctx);
        if (targetFile != null) {
            try {
                ensureFileDownloaded(targetFile);
                computeContentHash(targetFile);
            } catch (Exception e) {
                log.error("[LifecycleManager] Failed to download file for resume task {}: {}", taskId, e.getMessage());
                logManager.saveFailLog(taskId, "文件下载失败: " + e.getMessage());
                cleanSandbox(ctx);
                return;
            }
        }

        // Execute resume
        try {
            String lastCompletedNode = task.getLastCompletedNode();
            java.util.function.Consumer<NodeExecutionResult> onNodeCompleted = result ->
                    logManager.saveSingleNodeResult(jobId, ctx, result);
            List<NodeExecutionResult> results = orchestrator.resume(
                    plan, parsed.nodes(), parsed.sorted(), nodeMap, ctx, lastCompletedNode, onNodeCompleted);

            // 执行落盘指令（如果有）
            vfsSaveExecutor.executeAll(ctx);

            logManager.saveFinalStatus(jobId, ctx);

            log.info("[LifecycleManager] PipelineTask {} resumed successfully", taskId);
        } catch (Exception e) {
            log.error("[LifecycleManager] PipelineTask {} resume failed", taskId, e);
            logManager.saveFailLog(taskId, e.getMessage());
        } finally {
            cleanSandbox(ctx);
        }
    }

    private List<PipelineNode> buildExecutionPlan(List<Map<String, Object>> graphNodes,
                                                   List<String> sortedNodeIds,
                                                   Map<String, PipelineNode> nodeMap) {
        log.debug("[buildExecutionPlan] sortedNodeIds={}, nodeMap keys={}, graphNodes count={}",
                sortedNodeIds, nodeMap.keySet(), graphNodes.size());

        List<PipelineNode> plan = new ArrayList<>();
        for (String nodeId : sortedNodeIds) {
            String nodeName = findNodeName(graphNodes, nodeId);
            PipelineNode node = nodeMap.get(nodeName);
            log.debug("[buildExecutionPlan] nodeId={}, nodeName={}, nodeFound={}, isSystemOrInput={}",
                    nodeId, nodeName, (node != null), (node != null ? isSystemOrInputNode(node) : "N/A"));
            if (node != null && !isSystemOrInputNode(node)) {
                plan.add(node);
            }
        }
        log.debug("[buildExecutionPlan] final plan size={}, plan names={}",
                plan.size(), plan.stream().map(n -> NodeMetaReader.getNodeName(n)).toList());
        return plan;
    }

    private boolean isSystemOrInputNode(PipelineNode node) {
        NodeDef def = node.getClass().getAnnotation(NodeDef.class);
        if (def != null) {
            if (def.hiddenFromUI()) return true;
            if (def.type() == NodeType.INPUT || def.type() == NodeType.SYSTEM) return true;
        }
        return false;
    }

    private String findNodeName(List<Map<String, Object>> nodes, String id) {
        return nodes.stream().filter(n -> id.equals(n.get("id")))
                .map(n -> (String) n.get("name")).findFirst().orElse(id);
    }

    /**
     * 确保远端文件已下载到本地沙盒。
     * <p>
     * 对于 WebDAV/S3 等远端存储的文件，节点需要本地路径才能读取内容。
     * 如果 localPath 已存在（本地存储零拷贝），则跳过下载。
     */
    private void ensureFileDownloaded(VfsFile file) {
        // 本地文件：localPath 已存在，零拷贝，无需下载
        if (file.getLocalPath() != null && !file.getLocalPath().isBlank()) {
            log.info("[LifecycleManager] File already local: {}", file.getLocalPath());
            return;
        }

        // 远端文件：需要下载到沙盒
        if (file.getStorageNodeId() == null) {
            log.warn("[LifecycleManager] File has no storageNodeId, cannot download: {}", file.getFileName());
            return;
        }

        StorageNode storageNode = storageNodeRepository.findById(file.getStorageNodeId()).orElse(null);
        if (storageNode == null) {
            log.error("[LifecycleManager] StorageNode not found: {}", file.getStorageNodeId());
            return;
        }

        try {
            StorageAdapter adapter = storageAdapterRegistry.getAdapter(storageNode.getProviderType());
            Path localPath = adapter.downloadToSandbox(storageNode, file, "pipeline-" + UUID.randomUUID().toString().substring(0, 8));
            file.setLocalPath(localPath.toString());
            log.info("[LifecycleManager] Downloaded remote file to sandbox: {} → {}", file.getFileName(), localPath);
        } catch (Exception e) {
            log.error("[LifecycleManager] Failed to download file {} from storage node {}: {}",
                    file.getFileName(), file.getStorageNodeId(), e.getMessage(), e);
            throw new RuntimeException("文件下载失败: " + file.getFileName(), e);
        }
    }

    /**
     * 计算文件内容指纹（MD5），挂载到 VfsFile.contentHash。
     * <p>
     * 小文件(≤16MB)全量计算，大文件采样前4KB+中间4KB+后4KB+文件大小。
     * 计算失败不阻塞流程，仅记录警告。
     */
    private void computeContentHash(VfsFile file) {
        if (file.getContentHash() != null) {
            log.debug("[LifecycleManager] Content hash already computed: {}", file.getFileName());
            return;
        }
        if (file.getLocalPath() == null || file.getLocalPath().isBlank()) {
            log.debug("[LifecycleManager] No local path, skip content hash: {}", file.getFileName());
            return;
        }
        try {
            String hash = DigestUtil.computeContentHash(Path.of(file.getLocalPath()));
            file.setContentHash(hash);
            log.info("[LifecycleManager] Content hash computed: {} → {}", file.getFileName(), hash);
        } catch (Exception e) {
            log.warn("[LifecycleManager] Failed to compute content hash for {}: {}", file.getFileName(), e.getMessage());
        }
    }

    /**
     * 清理沙盒目录 — Task 级别清理。
     * 路径格式：/tmp/unified-media-cms/sandbox/{jobId}/{taskId}/
     */
    private void cleanSandbox(PipelineTaskContext ctx) {
        if (ctx.getJobId() == null || ctx.getTaskId() == null) return;
        try {
            java.nio.file.Path sandboxDir = java.nio.file.Path.of(
                    "/tmp/unified-media-cms/sandbox",
                    ctx.getJobId().toString(),
                    ctx.getTaskId().toString());
            if (java.nio.file.Files.exists(sandboxDir)) {
                java.nio.file.Files.walk(sandboxDir)
                        .sorted(java.util.Comparator.reverseOrder())
                        .forEach(p -> {
                            try { java.nio.file.Files.delete(p); } catch (Exception ignored) {}
                        });
                log.info("[LifecycleManager] Sandbox cleaned: {}", sandboxDir);
            }
        } catch (Exception e) {
            log.warn("[LifecycleManager] Failed to clean sandbox for task {}", ctx.getTaskId(), e);
        }
    }
}
