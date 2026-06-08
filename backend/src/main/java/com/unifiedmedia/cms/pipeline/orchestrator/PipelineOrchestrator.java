package com.unifiedmedia.cms.pipeline.orchestrator;

import com.unifiedmedia.cms.entity.Asset;
import com.unifiedmedia.cms.entity.MediaDetail;
import com.unifiedmedia.cms.entity.PipelineTask;
import com.unifiedmedia.cms.pipeline.core.*;
import com.unifiedmedia.cms.pipeline.core.annotation.NodeDef;
import com.unifiedmedia.cms.pipeline.payload.NodeExecutionResult;
import com.unifiedmedia.cms.pipeline.payload.PipelineKeys;
import com.unifiedmedia.cms.pipeline.payload.ScrapeCandidate;
import com.unifiedmedia.cms.repository.AssetRepository;
import com.unifiedmedia.cms.repository.BookDetailRepository;
import com.unifiedmedia.cms.repository.PipelineTaskRepository;
import com.unifiedmedia.cms.pipeline.mapper.AssetDraftMapper;
import com.unifiedmedia.cms.pipeline.mapper.MediaDetailDraftMapper;
import com.unifiedmedia.cms.pipeline.sync.AssetSyncService;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.*;

@Slf4j
@Service
@RequiredArgsConstructor
public class PipelineOrchestrator {

    private final TransactionTemplate txTemplate;
    private final AssetRepository assetRepository;
    private final BookDetailRepository bookDetailRepository;
    private final PipelineTaskRepository taskRepository;
    private final AssetDraftMapper assetDraftMapper;
    private final MediaDetailDraftMapper detailDraftMapper;
    private final AssetSyncService assetSyncService;
    private final ObjectMapper objectMapper;

    /**
     * 执行流水线节点计划。
     * <p>
     * 刮削阶段特殊处理：
     * <ul>
     *   <li>串行执行所有刮削节点，每个节点结果记录 scrapeStatus</li>
     *   <li>如果某个节点精确命中（SINGLE_RESULT）→ 使用该结果，后续刮削节点跳过</li>
     *   <li>全部搜完后：有SINGLE_RESULT用之；全NO_DATA标记待处理；全MULTI_RESULT暂停仲裁</li>
     *   <li>PENDING_ARBITRATION 时线程释放，不阻塞</li>
     *   <li>手动数据（dataSource=MANUAL）时，刮削节点跳过</li>
     * </ul>
     */
    public List<NodeExecutionResult> run(List<PipelineNode> executionPlan,
                                          List<Map<String, Object>> graphNodes,
                                          List<String> sortedNodeIds,
                                          Map<String, PipelineNode> nodeMap,
                                          PipelineTaskContext context) {

        List<NodeExecutionResult> results = new ArrayList<>();
        boolean hitSingleResult = false;
        boolean hasPendingArbitration = false;
        boolean pastScraperPhase = false;

        for (PipelineNode node : executionPlan) {
            String nodeName = NodeMetaReader.getNodeName(node);
            String nodeLabel = NodeMetaReader.getNodeLabel(node);
            injectNodeConfig(graphNodes, sortedNodeIds, nodeName, context);

            // --- canExecute check ---
            if (!node.canExecute(context)) {
                context.addLog("info", "节点 " + nodeLabel + " 不满足执行条件，跳过");
                results.add(new NodeExecutionResult(
                        nodeName, nodeLabel, "SKIPPED", 0L,
                        List.copyOf(context.drainLogs()), "Precondition not met"));
                continue;
            }

            // --- Manual override: skip all scraper nodes ---
            if (isScraperNode(node) && context.getAssetDraft() != null && context.getAssetDraft().isManualOverride()) {
                context.addLog("info", "手动数据优先，跳过刮削节点: " + nodeLabel);
                results.add(new NodeExecutionResult(
                        nodeName, nodeLabel, "SKIPPED", 0L,
                        List.copyOf(context.drainLogs()), "Manual override",
                        ScrapeStatus.ARBITRATION_RESOLVED));
                continue;
            }

            // --- Scraper node logic ---
            if (isScraperNode(node)) {
                // Already hit a single result → skip remaining scrapers
                if (hitSingleResult) {
                    results.add(new NodeExecutionResult(
                            nodeName, nodeLabel, "SKIPPED", 0L,
                            List.of(), "Already matched by previous scraper",
                            ScrapeStatus.SINGLE_RESULT));
                    continue;
                }

                long start = System.currentTimeMillis();
                ScrapeStatus scrapeStatus = null;

                try {
                    node.execute(context);

                    // Check if a single result was auto-applied
                    ScrapeCandidate selected = context.getPipelineData(
                            PipelineKeys.SELECTED_RESULT, ScrapeCandidate.class);
                    if (selected != null) {
                        hitSingleResult = true;
                        scrapeStatus = ScrapeStatus.SINGLE_RESULT;
                    } else {
                        scrapeStatus = ScrapeStatus.NO_DATA;
                    }

                    // Commit successful scrape result (SINGLE_RESULT or NO_DATA)
                    if (node instanceof EntityDataOperator && context.getAssetDraft() != null) {
                        commitDraft(context);
                    }

                    results.add(new NodeExecutionResult(
                            nodeName, nodeLabel, "SUCCESS",
                            System.currentTimeMillis() - start,
                            List.copyOf(context.drainLogs()), null, scrapeStatus));

                } catch (ArbitrationRequiredException e) {
                    scrapeStatus = ScrapeStatus.MULTI_RESULT;
                    hasPendingArbitration = true;
                    results.add(new NodeExecutionResult(
                            nodeName, nodeLabel, "PENDING_ARBITRATION",
                            System.currentTimeMillis() - start,
                            List.copyOf(context.drainLogs()), e.getMessage(), scrapeStatus));

                    // Cache arbitration candidates to Task entity for later retrieval
                    cacheArbitrationCandidates(context.getTaskId(), e);

                    // Do NOT commit draft — data is incomplete, awaiting manual selection
                    // Don't break — continue to other scrapers to check if one hits exactly

                } catch (Exception e) {
                    log.error("[PipelineOrchestrator] Scraper node {} failed: {}", nodeName, e.getMessage());
                    results.add(new NodeExecutionResult(
                            nodeName, nodeLabel, "FAILED",
                            System.currentTimeMillis() - start,
                            List.copyOf(context.drainLogs()), e.getMessage(), scrapeStatus));
                    break;
                }

                continue;
            }

            // --- Non-scraper node ---

            // If we have pending arbitration and haven't hit a single result,
            // pause — don't execute further nodes
            if (hasPendingArbitration && !hitSingleResult) {
                log.info("[PipelineOrchestrator] Pausing for arbitration. Skipping remaining nodes.");
                break;
            }

            pastScraperPhase = true;

            long start = System.currentTimeMillis();
            try {
                node.execute(context);

                if (node instanceof EntityDataOperator && context.getAssetDraft() != null) {
                    commitDraft(context);
                }

                results.add(new NodeExecutionResult(
                        nodeName, nodeLabel, "SUCCESS",
                        System.currentTimeMillis() - start,
                        List.copyOf(context.drainLogs()), null));

            } catch (Exception e) {
                log.error("[PipelineOrchestrator] Node {} failed: {}", nodeName, e.getMessage());
                results.add(new NodeExecutionResult(
                        nodeName, nodeLabel, "FAILED",
                        System.currentTimeMillis() - start,
                        List.copyOf(context.drainLogs()), e.getMessage()));
                break;
            }
        }

        return results;
    }

    /**
     * Resume a paused task (PENDING_ARBITRATION resolved or manual search).
     * <p>
     * Strategy:
     * <ul>
     *   <li>If can determine checkpoint (lastCompletedNode) → resume from checkpoint (C)</li>
     *   <li>Otherwise → re-run with data, skip all scrapers (B)</li>
     *   <li>If downstream has DataWriterNode → need to re-run for file I/O</li>
     *   <li>If no DataWriterNode downstream → apply data directly, no re-run needed</li>
     * </ul>
     */
    public List<NodeExecutionResult> resume(List<PipelineNode> executionPlan,
                                             List<Map<String, Object>> graphNodes,
                                             List<String> sortedNodeIds,
                                             Map<String, PipelineNode> nodeMap,
                                             PipelineTaskContext context,
                                             String lastCompletedNode) {

        // Mark manual override so scrapers will be skipped
        if (context.getAssetDraft() != null) {
            context.getAssetDraft().setDataSource(AssetDraft.DataSource.MANUAL);
        }

        // Determine resume point
        boolean shouldResumeFromCheckpoint = lastCompletedNode != null && !lastCompletedNode.isBlank();

        if (shouldResumeFromCheckpoint) {
            // C: Resume from checkpoint — skip nodes up to and including lastCompletedNode
            boolean pastCheckpoint = false;
            List<PipelineNode> remainingNodes = new ArrayList<>();

            for (PipelineNode node : executionPlan) {
                String nodeName = NodeMetaReader.getNodeName(node);
                if (pastCheckpoint) {
                    remainingNodes.add(node);
                } else if (nodeName.equals(lastCompletedNode)) {
                    pastCheckpoint = true;
                    // Don't add this node — it already completed
                }
            }

            return run(remainingNodes, graphNodes, sortedNodeIds, nodeMap, context);
        } else {
            // B: Re-run all nodes, skip scrapers (manual override flag set above)
            return run(executionPlan, graphNodes, sortedNodeIds, nodeMap, context);
        }
    }

    /**
     * Check if downstream from a given node contains any DataWriterNode.
     */
    public boolean hasDownstreamDataWriter(List<PipelineNode> executionPlan, String afterNodeName) {
        boolean pastNode = false;
        for (PipelineNode node : executionPlan) {
            if (pastNode && node instanceof DataWriterNode) {
                return true;
            }
            String nodeName = NodeMetaReader.getNodeName(node);
            if (nodeName.equals(afterNodeName)) {
                pastNode = true;
            }
        }
        return false;
    }

    /**
     * Cache arbitration candidates from ArbitrationRequiredException to Task.arbitrationData.
     */
    private void cacheArbitrationCandidates(UUID taskId, ArbitrationRequiredException e) {
        if (taskId == null) return;
        try {
            Object payload = e.getArbitrationPayload();
            if (payload == null) return;
            String json = objectMapper.writeValueAsString(payload);
            taskRepository.findById(taskId).ifPresent(task -> {
                task.setArbitrationData(json);
                taskRepository.save(task);
                log.info("[PipelineOrchestrator] Cached arbitration data for task {}", taskId);
            });
        } catch (Exception ex) {
            log.warn("[PipelineOrchestrator] Failed to cache arbitration data for task {}", taskId, ex);
        }
    }

    private void commitDraft(PipelineTaskContext context) {
        txTemplate.executeWithoutResult(status -> {
            Asset managedAsset = assetRepository.findById(context.getAssetId())
                    .orElseThrow(() -> new IllegalStateException("Asset not found: " + context.getAssetId()));
            assetDraftMapper.mergeDraftToEntity(context.getAssetDraft(), managedAsset);

            MediaDetail managedDetail = bookDetailRepository.findByAssetId(context.getAssetId()).orElse(null);
            if (context.getDetailDraft() != null) {
                // BookDetail 不存在时创建新记录（首次刮削场景）
                if (managedDetail == null) {
                    managedDetail = com.unifiedmedia.cms.entity.BookDetail.builder()
                            .assetId(context.getAssetId()).build();
                }
                detailDraftMapper.mergeDraftToEntity(context.getDetailDraft(), managedDetail);
                if (managedDetail instanceof com.unifiedmedia.cms.entity.BookDetail bd) {
                    bookDetailRepository.save(bd);
                }
            }

            assetSyncService.syncPendingData(context.getAssetDraft(), managedAsset);
            assetRepository.save(managedAsset);

            context.setAssetDraft(assetDraftMapper.createDraftFromEntity(managedAsset));
            if (managedDetail != null) {
                context.setDetailDraft(detailDraftMapper.createDraftFromEntity(managedDetail));
            }
        });
    }

    private boolean isScraperNode(PipelineNode node) {
        NodeDef def = node.getClass().getAnnotation(NodeDef.class);
        if (def == null) return false;
        return def.name().contains("Scraper");
    }

    private void injectNodeConfig(List<Map<String, Object>> graphNodes, List<String> sortedNodeIds,
                                   String nodeName, TaskContext ctx) {
        for (String nodeId : sortedNodeIds) {
            Map<String, Object> def = findNodeDef(graphNodes, nodeId);
            if (nodeName.equals(def.get("name"))) {
                Object cfg = def.get("config");
                if (cfg instanceof Map<?, ?> m) {
                    m.forEach((k, v) -> {
                        if (k instanceof String keyStr) ctx.setPipelineData(keyStr, v);
                    });
                }
                Object cond = def.get("condition");
                if (cond instanceof String s && !s.isBlank()) {
                    ctx.setPipelineData(PipelineKeys.ROUTER_CONDITION, s);
                }
                break;
            }
        }
    }

    private Map<String, Object> findNodeDef(List<Map<String, Object>> nodes, String id) {
        return nodes.stream().filter(n -> id.equals(n.get("id"))).findFirst().orElse(Map.of());
    }
}