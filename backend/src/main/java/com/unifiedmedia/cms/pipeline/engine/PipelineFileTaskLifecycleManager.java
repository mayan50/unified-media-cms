package com.unifiedmedia.cms.pipeline.engine;

import com.unifiedmedia.cms.entity.PipelineJob;
import com.unifiedmedia.cms.entity.PipelineTask;
import com.unifiedmedia.cms.pipeline.core.*;
import com.unifiedmedia.cms.pipeline.core.annotation.NodeDef;
import com.unifiedmedia.cms.pipeline.executor.VfsSaveExecutor;
import com.unifiedmedia.cms.pipeline.mapper.AssetDraftMapper;
import com.unifiedmedia.cms.pipeline.mapper.MediaDetailDraftMapper;
import com.unifiedmedia.cms.pipeline.orchestrator.PipelineOrchestrator;
import com.unifiedmedia.cms.pipeline.payload.NodeExecutionResult;
import com.unifiedmedia.cms.plugin.NodeRegistry;
import com.unifiedmedia.cms.repository.PipelineJobRepository;
import com.unifiedmedia.cms.repository.BookDetailRepository;
import com.unifiedmedia.cms.repository.PipelineTaskRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.annotation.Async;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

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

    public void executeFilePipeline(UUID jobId, VfsFile file, Map<String, Object> globalConfigs,
                                     List<Map<String, Object>> graphNodes, List<String> sortedNodeIds,
                                     Map<String, PipelineNode> nodeMap) {
        log.info("[LifecycleManager] Processing file: {}", file.getFileName());
        PipelineTaskContext ctx = null;
        try {
            ctx = contextFactory.buildContext(jobId, file, globalConfigs);
            logManager.saveStartLog(ctx.getTaskId(), jobId, ctx, "系统前置检查完成，源文件已就绪");

            List<PipelineNode> plan = buildExecutionPlan(graphNodes, sortedNodeIds, nodeMap);
            List<NodeExecutionResult> results = orchestrator.run(plan, graphNodes, sortedNodeIds, nodeMap, ctx);

            // 执行落盘指令（如果有）
            vfsSaveExecutor.executeAll(ctx);

            logManager.saveNodeResults(jobId, ctx, results);
            logManager.saveFinalStatus(jobId, ctx);
        } catch (Exception e) {
            log.error("[LifecycleManager] PipelineTask failed for file: {}", file.getFileName(), e);
            if (ctx != null) logManager.saveFailLog(ctx.getTaskId(), e.getMessage());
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

        // Execute resume
        try {
            String lastCompletedNode = task.getLastCompletedNode();
            List<NodeExecutionResult> results = orchestrator.resume(
                    plan, parsed.nodes(), parsed.sorted(), nodeMap, ctx, lastCompletedNode);

            // 执行落盘指令（如果有）
            vfsSaveExecutor.executeAll(ctx);

            logManager.saveNodeResults(jobId, ctx, results);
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
        List<PipelineNode> plan = new ArrayList<>();
        for (String nodeId : sortedNodeIds) {
            String nodeName = findNodeName(graphNodes, nodeId);
            PipelineNode node = nodeMap.get(nodeName);
            if (node != null && !isSystemOrInputNode(node)) {
                plan.add(node);
            }
        }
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
