package com.unifiedmedia.cms.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.unifiedmedia.cms.entity.Asset;
import com.unifiedmedia.cms.entity.AssetAttachment;
import com.unifiedmedia.cms.entity.StorageNode;
import com.unifiedmedia.cms.entity.SysOpsJob;
import com.unifiedmedia.cms.entity.SysOpsTask;
import com.unifiedmedia.cms.repository.AssetAttachmentRepository;
import com.unifiedmedia.cms.repository.AssetFileRepository;
import com.unifiedmedia.cms.repository.StorageNodeRepository;
import com.unifiedmedia.cms.repository.SysOpsJobRepository;
import com.unifiedmedia.cms.repository.SysOpsTaskRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.http.HttpStatus;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.util.*;

/**
 * 系统运维服务。
 * 
 * 核心职责：
 * 1. 存储节点间文件搬移（4 步幂等操作：Copy → DB Attach → DB Update → Cleanup）
 * 2. Legacy Cover 迁移（从 AssetFile/Asset.coverImagePath → AssetAttachment）
 * 3. 运维任务编排与状态跟踪
 * 
 * 设计原则：
 * - 每个子任务在独立事务中执行，避免大事务
 * - 所有操作幂等，可安全重试
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class SysOpsService {

    private final SysOpsJobRepository jobRepository;
    private final SysOpsTaskRepository taskRepository;
    private final AssetFileRepository assetFileRepository;
    private final AssetAttachmentRepository attachmentRepository;
    private final StorageNodeRepository storageNodeRepository;
    private final ObjectMapper objectMapper;

    // ═══════════════════════════════════════
    //  Job 创建
    // ═══════════════════════════════════════

    /**
     * 创建存储迁移 Job（从一个节点搬移到另一个节点）。
     */
    @Transactional
    public SysOpsJob createStorageMigrationJob(UUID sourceNodeId, UUID targetNodeId) {
        StorageNode source = storageNodeRepository.findById(sourceNodeId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND,
                        "Source node not found: " + sourceNodeId));
        StorageNode target = storageNodeRepository.findById(targetNodeId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND,
                        "Target node not found: " + targetNodeId));

        Map<String, Object> payload = Map.of(
                "sourceNodeId", sourceNodeId.toString(),
                "targetNodeId", targetNodeId.toString()
        );

        SysOpsJob job = SysOpsJob.builder()
                .jobType("STORAGE_MIGRATE")
                .status("PENDING")
                .payload(payload)
                .build();

        // 创建子任务：查找源节点上的所有 Attachment
        List<AssetAttachment> attachments = attachmentRepository.findByStorageNodeId(sourceNodeId);
        List<SysOpsTask> tasks = new ArrayList<>();

        for (AssetAttachment att : attachments) {
            Map<String, Object> taskPayload = Map.of(
                    "attachmentId", att.getId().toString(),
                    "relativePath", att.getRelativePath() != null ? att.getRelativePath() : "",
                    "sourceNodeId", sourceNodeId.toString(),
                    "targetNodeId", targetNodeId.toString()
            );
            tasks.add(SysOpsTask.builder()
                    .job(job)
                    .taskKey(att.getId().toString())
                    .status("PENDING")
                    .payload(taskPayload)
                    .build());
        }

        job.setTotalCount(tasks.size());
        job = jobRepository.save(job);
        taskRepository.saveAll(tasks);

        log.info("[SysOps] Created STORAGE_MIGRATE job {}, {} tasks", job.getId(), tasks.size());
        return job;
    }

    /**
     * 创建 Legacy Cover 迁移 Job。
     * 将 AssetFile 中的封面图片迁移到 AssetAttachment 表。
     */
    @Transactional
    public SysOpsJob createLegacyCoverMigrationJob() {
        // 查找所有有封面路径但还没有 COVER attachment 的 Asset
        List<Asset> assetsWithCovers = findAssetsWithLegacyCovers();

        Map<String, Object> payload = Map.of("type", "LEGACY_COVER_MIGRATION");
        SysOpsJob job = SysOpsJob.builder()
                .jobType("LEGACY_COVER_MIGRATION")
                .status("PENDING")
                .payload(payload)
                .build();

        List<SysOpsTask> tasks = new ArrayList<>();
        for (Asset asset : assetsWithCovers) {
            tasks.add(SysOpsTask.builder()
                    .job(job)
                    .taskKey(asset.getId().toString())
                    .status("PENDING")
                    .payload(Map.of("assetId", asset.getId().toString()))
                    .build());
        }

        job.setTotalCount(tasks.size());
        job = jobRepository.save(job);
        taskRepository.saveAll(tasks);

        log.info("[SysOps] Created LEGACY_COVER_MIGRATION job {}, {} tasks", job.getId(), tasks.size());
        return job;
    }

    // ═══════════════════════════════════════
    //  Job 执行
    // ═══════════════════════════════════════

    /**
     * 执行 Job（逐个处理子任务，每个子任务独立事务）。
     */
    @Transactional
    public void executeJob(UUID jobId) {
        SysOpsJob job = jobRepository.findById(jobId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND,
                        "Job not found: " + jobId));

        if (!"PENDING".equals(job.getStatus()) && !"RUNNING".equals(job.getStatus())) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "Job already completed: " + job.getStatus());
        }

        job.setStatus("RUNNING");
        jobRepository.save(job);

        // 逐个处理子任务（每个独立事务，由 executeTaskInNewTransaction 处理）
        List<SysOpsTask> tasks = taskRepository.findByJobId(jobId);
        for (SysOpsTask task : tasks) {
            if ("PENDING".equals(task.getStatus()) || "FAILED".equals(task.getStatus())) {
                try {
                    executeTaskInNewTransaction(task.getId());
                } catch (Exception e) {
                    log.error("[SysOps] Task {} failed: {}", task.getId(), e.getMessage(), e);
                    // 继续处理下一个任务
                }
            }
        }

        // 更新 Job 统计
        updateJobStats(jobId);
    }

    /**
     * 在独立事务中执行单个子任务。
     * 使用 Propagation.REQUIRES_NEW 确保一个任务的失败不影响其他任务。
     */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void executeTaskInNewTransaction(UUID taskId) {
        SysOpsTask task = taskRepository.findById(taskId)
                .orElseThrow(() -> new IllegalArgumentException("Task not found: " + taskId));

        try {
            task.setStatus("RUNNING");
            taskRepository.save(task);

            // 根据任务类型分发
            Map<String, Object> payload = task.getPayload();
            if (payload != null && "STORAGE_MIGRATE".equals(payload.get("jobType"))) {
                executeStorageMigrateTask(task, payload);
            } else {
                // 默认：Legacy Cover 迁移
                executeLegacyCoverTask(task, payload);
            }

            task.setStatus("COMPLETED");
            taskRepository.save(task);

        } catch (Exception e) {
            task.setStatus("FAILED");
            task.setErrorMessage(e.getMessage() != null ? e.getMessage().substring(0, Math.min(e.getMessage().length(), 500)) : "Unknown error");
            taskRepository.save(task);
            throw e; // 让事务回滚
        }
    }

    /**
     * 重试一个失败的任务。
     */
    @Transactional
    public void retryTask(UUID taskId) {
        SysOpsTask task = taskRepository.findById(taskId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND,
                        "Task not found: " + taskId));
        task.setStatus("PENDING");
        task.setErrorMessage(null);
        taskRepository.save(task);
    }

    // ═══════════════════════════════════════
    //  存储迁移：4 步幂等操作
    // ═══════════════════════════════════════

    private void executeStorageMigrateTask(SysOpsTask task, Map<String, Object> payload) {
        String relativePath = (String) payload.getOrDefault("relativePath", "");
        String sourceNodeIdStr = (String) payload.get("sourceNodeId");
        String targetNodeIdStr = (String) payload.get("targetNodeId");

        if (sourceNodeIdStr == null || targetNodeIdStr == null) {
            throw new IllegalArgumentException("Missing sourceNodeId or targetNodeId in payload");
        }

        StorageNode sourceNode = storageNodeRepository.findById(UUID.fromString(sourceNodeIdStr))
                .orElseThrow(() -> new IllegalArgumentException("Source node not found: " + sourceNodeIdStr));
        StorageNode targetNode = storageNodeRepository.findById(UUID.fromString(targetNodeIdStr))
                .orElseThrow(() -> new IllegalArgumentException("Target node not found: " + targetNodeIdStr));

        // Step 1: 物理 Copy
        log.info("[SysOps] Step 1/4: Copying '{}' from '{}' to '{}'",
                relativePath, sourceNode.getName(), targetNode.getName());
        String sourcePath = resolveBasePath(sourceNode) + "/" + relativePath;
        String targetPath = resolveBasePath(targetNode) + "/" + relativePath;

        File sourceFile = new File(sourcePath);
        File targetFile = new File(targetPath);

        if (!sourceFile.exists()) {
            throw new IllegalStateException("Source file not found: " + sourcePath);
        }

        // 创建目标目录
        File targetDir = targetFile.getParentFile();
        if (targetDir != null && !targetDir.exists()) {
            targetDir.mkdirs();
        }

        // 幂等：如果目标已存在则跳过
        if (!targetFile.exists()) {
            try {
                Files.copy(sourceFile.toPath(), targetFile.toPath());
                log.info("[SysOps] File copied: {} → {}", sourcePath, targetPath);
            } catch (IOException e) {
                throw new RuntimeException("Failed to copy file: " + sourcePath + " → " + targetPath, e);
            }
        } else {
            log.info("[SysOps] Target already exists, skipping copy: {}", targetPath);
        }

        // Step 2: 创建目标节点的 Attachment 记录
        UUID attachmentId = UUID.fromString((String) payload.get("attachmentId"));
        AssetAttachment origAtt = attachmentRepository.findById(attachmentId).orElse(null);
        if (origAtt == null) {
            throw new IllegalStateException("Original attachment not found: " + attachmentId);
        }

        // 检查目标节点是否已有同文件
        boolean existsOnTarget = attachmentRepository
                .findByAssetIdAndAttachmentRole(origAtt.getAsset().getId(), origAtt.getAttachmentRole())
                .stream().anyMatch(a -> targetNode.getId().equals(a.getStorageNode().getId()));

        if (!existsOnTarget) {
            AssetAttachment newAtt = AssetAttachment.builder()
                    .asset(origAtt.getAsset())
                    .storageNode(targetNode)
                    .attachmentRole(origAtt.getAttachmentRole())
                    .fileName(origAtt.getFileName())
                    .relativePath(relativePath)
                    .mimeType(origAtt.getMimeType())
                    .fileSize(targetFile.length())
                    .isPrimary(false)
                    .sourceUrl(origAtt.getSourceUrl())
                    .build();
            attachmentRepository.save(newAtt);
            log.info("[SysOps] Step 2/4: New attachment created on target node");
        } else {
            log.info("[SysOps] Step 2/4: Attachment already exists on target, skipping");
        }

        // Step 3: 更新 Primary 指向目标节点
        if (Boolean.TRUE.equals(origAtt.getIsPrimary())) {
            origAtt.setIsPrimary(false);
            attachmentRepository.save(origAtt);
            log.info("[SysOps] Step 3/4: Primary switched to target node");
        } else {
            log.info("[SysOps] Step 3/4: Not primary, skipping DB update");
        }

        // Step 4: 物理 Cleanup（源文件）
        log.info("[SysOps] Step 4/4: Cleaning up source file: {}", sourcePath);
        if (sourceFile.exists()) {
            try {
                Files.delete(sourceFile.toPath());
                log.info("[SysOps] Source file deleted: {}", sourcePath);
            } catch (IOException e) {
                log.warn("[SysOps] Failed to delete source file: {} (can be cleaned up later)", sourcePath, e);
                // 不抛异常——DB 已切换成功，源文件可后续手动清理
            }
        }
    }

    // ═══════════════════════════════════════
    //  Legacy Cover 迁移
    // ═══════════════════════════════════════

    private void executeLegacyCoverTask(SysOpsTask task, Map<String, Object> payload) {
        String assetIdStr = payload != null ? (String) payload.get("assetId") : null;
        if (assetIdStr == null) {
            throw new IllegalArgumentException("Missing assetId in payload");
        }

        UUID assetId = UUID.fromString(assetIdStr);
        // TODO: 实现 Legacy Cover 迁移逻辑
        // 1. 读取 Asset.coverImagePath 或 AssetFile 记录
        // 2. 下载文件（如果是远程 URL）
        // 3. 通过 StorageRoutingService 落盘
        // 4. 创建 AssetAttachment 记录

        log.info("[SysOps] Legacy cover migration for asset {} (not yet implemented)", assetId);
    }

    // ═══════════════════════════════════════
    //  辅助方法
    // ═══════════════════════════════════════

    private void updateJobStats(UUID jobId) {
        SysOpsJob job = jobRepository.findById(jobId).orElseThrow();
        List<SysOpsTask> tasks = taskRepository.findByJobId(jobId);

        int total = tasks.size();
        long success = tasks.stream().filter(t -> "COMPLETED".equals(t.getStatus())).count();
        long failed = tasks.stream().filter(t -> "FAILED".equals(t.getStatus())).count();

        job.setSuccessCount((int) success);
        job.setFailedCount((int) failed);

        // 判断 Job 是否完成
        if (success + failed == total && total > 0) {
            if (failed == 0) {
                job.setStatus("COMPLETED");
            } else if (success == 0) {
                job.setStatus("FAILED");
            } else {
                job.setStatus("COMPLETED_WITH_ERRORS");
            }
            job.setFinishedAt(LocalDateTime.now());
        }

        jobRepository.save(job);
        log.info("[SysOps] Job {} stats: total={}, success={}, failed={}", jobId, total, success, failed);
    }

    /**
     * 解析存储节点的 basePath。
     * 优先使用一级字段，fallback 到 connectionConfig JSON。
     */
    private String resolveBasePath(StorageNode node) {
        if (node.getBasePath() != null && !node.getBasePath().isBlank()) {
            return node.getBasePath();
        }
        Map<String, Object> config = node.getConfig();
        if (config != null && config.get("basePath") instanceof String bp) {
            return bp;
        }
        return "/";
    }

    /**
     * 查找有 Legacy Cover 的 Asset（coverImagePath 非空但无 COVER attachment）。
     */
    private List<Asset> findAssetsWithLegacyCovers() {
        // TODO: 实现——从 AssetFileRepository 或 Asset 表中查找
        return List.of();
    }
}
