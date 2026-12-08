package com.unifiedmedia.cms.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.unifiedmedia.cms.entity.*;
import com.unifiedmedia.cms.pipeline.core.PipelineTaskStatus;
import com.unifiedmedia.cms.pipeline.core.OpsJobStatus;
import com.unifiedmedia.cms.pipeline.core.OpsTaskStatus;
import com.unifiedmedia.cms.repository.*;
import com.unifiedmedia.cms.websocket.WebSocketOpsEventPublisher;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.annotation.Async;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.http.HttpStatus;

import java.io.*;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.util.*;
import java.util.function.Supplier;

/**
 * 系统运维服务 — 完整版。
 *
 * 核心职责：
 * 1. 存储节点间文件搬移（4 步幂等：Copy → DB 切换 → 源文件入 trash → 异步 GC）
 * 2. 兼容 asset_files 和 asset_attachments（通过 payload.targetTable 区分）
 * 3. 迁移范围选项（ALL / FILES_ONLY / ATTACHMENTS_ONLY / CATEGORY）
 * 4. 暂停/取消机制（PAUSED / CANCELLED，I/O 中断 + 残缺文件清理）
 * 5. Legacy Cover 迁移
 * 6. 定时 GC（凌晨 3 点清理 trash_files）
 * 7. 定时兜底扫描（孤儿 Job 自动触发）
 *
 * 设计原则：
 * - 每个子任务在独立事务中执行，避免大事务
 * - 所有操作幂等，可安全重试
 * - 物理删除失败不回滚迁移事务（源文件入 trash）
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
    private final TrashFileRepository trashFileRepository;
    private final com.unifiedmedia.cms.content.TrashReclamation reclamation;
    private final PipelineTaskRepository pipelineTaskRepository;
    private final WebSocketOpsEventPublisher opsEventPublisher;
    private final ObjectMapper objectMapper;
    private final com.unifiedmedia.cms.pipeline.storage.StorageAdapterRegistry adapterRegistry;
    private final com.unifiedmedia.cms.content.ManagedResourceCleanup resourceCleanup;

    /** 文件拷贝 buffer 大小：8MB */
    private static final int COPY_BUFFER_SIZE = 8 * 1024 * 1024;

    /** Job 类型常量 */
    private static final String JOB_TYPE_STORAGE_MIGRATE = "STORAGE_MIGRATE";
    private static final String JOB_TYPE_LEGACY_COVER = "LEGACY_COVER_MIGRATION";

    /** Trash 文件来源 */
    private static final String TRASH_SOURCE_MIGRATION = "MIGRATION";

    /** Trash 文件状态 */
    private static final String TRASH_STATUS_PENDING = "PENDING";

    // ═══════════════════════════════════════
    //  Job 创建
    // ═══════════════════════════════════════

    /**
     * 创建存储迁移 Job（支持范围选项）。
     *
     * @param sourceNodeId 源节点
     * @param targetNodeId 目标节点
     * @param scope        迁移范围：ALL / FILES_ONLY / ATTACHMENTS_ONLY / CATEGORY:BOOK 等
     */
    @Transactional
    public SysOpsJob createStorageMigrationJob(UUID sourceNodeId, UUID targetNodeId, String scope) {
        requireExplicitMigrationDestination();
        StorageNode source = storageNodeRepository.findById(sourceNodeId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND,
                        "Source node not found: " + sourceNodeId));
        StorageNode target = storageNodeRepository.findById(targetNodeId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND,
                        "Target node not found: " + targetNodeId));

        // 防呆：源节点和目标节点不能相同
        if (sourceNodeId.equals(targetNodeId)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "Source and target nodes must be different");
        }

        // 防呆：目标节点不能是只读
        if (Boolean.TRUE.equals(target.getIsReadonly())) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "Target node is read-only: " + target.getName());
        }

        // 防呆：源节点或目标节点不能正在维护中
        if (Boolean.TRUE.equals(source.getIsMaintaining())) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "Source node is under maintenance: " + source.getName());
        }
        if (Boolean.TRUE.equals(target.getIsMaintaining())) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "Target node is under maintenance: " + target.getName());
        }

        // 防呆：源节点上不能有正在执行的 Pipeline 任务
        List<String> activeStatuses = List.of(
                PipelineTaskStatus.PENDING.name(),
                PipelineTaskStatus.QUEUED.name(),
                PipelineTaskStatus.RUNNING.name(),
                PipelineTaskStatus.PENDING_ARBITRATION.name());
        long activeTaskCount = pipelineTaskRepository.countActiveTasksOnStorageNode(sourceNodeId, activeStatuses);
        if (activeTaskCount > 0) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "Source node has " + activeTaskCount + " active pipeline task(s). Stop or wait for them before migrating.");
        }

        // 标记源节点为维护中，防止迁移期间新写入路由到源节点
        source.setIsMaintaining(true);
        storageNodeRepository.save(source);

        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("sourceNodeId", sourceNodeId.toString());
        payload.put("targetNodeId", targetNodeId.toString());
        payload.put("scope", scope);

        SysOpsJob job = SysOpsJob.builder()
                .jobType(JOB_TYPE_STORAGE_MIGRATE)
                .status(OpsJobStatus.PENDING.name())
                .payload(payload)
                .build();

        List<SysOpsTask> tasks = new ArrayList<>();

        // 根据范围生成子任务
        String effectiveScope = scope != null ? scope : "ALL";

        if ("ALL".equals(effectiveScope) || "ATTACHMENTS_ONLY".equals(effectiveScope)) {
            List<AssetAttachment> attachments = attachmentRepository.findByStorageNodeId(sourceNodeId);
            for (AssetAttachment att : attachments) {
                Map<String, Object> taskPayload = new LinkedHashMap<>();
                taskPayload.put("targetTable", "asset_attachments");
                taskPayload.put("fileId", att.getId().toString());
                taskPayload.put("relativePath", att.getRelativePath() != null ? att.getRelativePath() : "");
                taskPayload.put("sourceNodeId", sourceNodeId.toString());
                taskPayload.put("targetNodeId", targetNodeId.toString());
                taskPayload.put("fileSize", att.getFileSize() != null ? att.getFileSize() : 0L);
                tasks.add(SysOpsTask.builder()
                        .job(job)
                        .taskKey("att_" + att.getId().toString())
                        .status(OpsTaskStatus.PENDING.name())
                        .payload(taskPayload)
                        .build());
            }
        }

        if ("ALL".equals(effectiveScope) || "FILES_ONLY".equals(effectiveScope)) {
            List<AssetFile> files = assetFileRepository.findByStorageNodeId(sourceNodeId);
            for (AssetFile file : files) {
                Map<String, Object> taskPayload = new LinkedHashMap<>();
                taskPayload.put("targetTable", "asset_files");
                taskPayload.put("fileId", file.getId().toString());
                taskPayload.put("relativePath", file.getRemotePath() != null ? file.getRemotePath() : "");
                taskPayload.put("sourceNodeId", sourceNodeId.toString());
                taskPayload.put("targetNodeId", targetNodeId.toString());
                taskPayload.put("fileSize", file.getFileSize() != null ? file.getFileSize() : 0L);
                tasks.add(SysOpsTask.builder()
                        .job(job)
                        .taskKey("file_" + file.getId().toString())
                        .status(OpsTaskStatus.PENDING.name())
                        .payload(taskPayload)
                        .build());
            }
        }

        if (effectiveScope.startsWith("CATEGORY:")) {
            String mediaType = effectiveScope.substring("CATEGORY:".length());
            // 附件按分类
            List<AssetAttachment> attachments = attachmentRepository.findByStorageNodeIdAndMediaType(sourceNodeId, mediaType);
            for (AssetAttachment att : attachments) {
                Map<String, Object> taskPayload = new LinkedHashMap<>();
                taskPayload.put("targetTable", "asset_attachments");
                taskPayload.put("fileId", att.getId().toString());
                taskPayload.put("relativePath", att.getRelativePath() != null ? att.getRelativePath() : "");
                taskPayload.put("sourceNodeId", sourceNodeId.toString());
                taskPayload.put("targetNodeId", targetNodeId.toString());
                taskPayload.put("fileSize", att.getFileSize() != null ? att.getFileSize() : 0L);
                tasks.add(SysOpsTask.builder()
                        .job(job)
                        .taskKey("att_" + att.getId().toString())
                        .status(OpsTaskStatus.PENDING.name())
                        .payload(taskPayload)
                        .build());
            }
            // 主文件按分类
            List<AssetFile> files = assetFileRepository.findByStorageNodeIdAndMediaType(sourceNodeId, mediaType);
            for (AssetFile file : files) {
                Map<String, Object> taskPayload = new LinkedHashMap<>();
                taskPayload.put("targetTable", "asset_files");
                taskPayload.put("fileId", file.getId().toString());
                taskPayload.put("relativePath", file.getRemotePath() != null ? file.getRemotePath() : "");
                taskPayload.put("sourceNodeId", sourceNodeId.toString());
                taskPayload.put("targetNodeId", targetNodeId.toString());
                taskPayload.put("fileSize", file.getFileSize() != null ? file.getFileSize() : 0L);
                tasks.add(SysOpsTask.builder()
                        .job(job)
                        .taskKey("file_" + file.getId().toString())
                        .status(OpsTaskStatus.PENDING.name())
                        .payload(taskPayload)
                        .build());
            }
        }

        job.setTotalCount(tasks.size());
        // 0 个 task 的 Job 直接标记完成
        if (tasks.isEmpty()) {
            job.setStatus(OpsJobStatus.COMPLETED.name());
        }
        job = jobRepository.save(job);
        if (!tasks.isEmpty()) {
            taskRepository.saveAll(tasks);
        }

        log.info("[SysOps] Created STORAGE_MIGRATE job {}, scope={}, {} tasks", job.getId(), effectiveScope, tasks.size());
        return job;
    }

    /** 旧调用没有目标目录；在生成 Job 或设置维护标志之前拒绝，不猜测落盘位置。 */
    private static void requireExplicitMigrationDestination() {
        throw new ResponseStatusException(HttpStatus.CONFLICT,
                "存储迁移暂不可用：取消根目录后需要明确目标目录及重名处理规则，请先使用整理流程");
    }

    /**
     * 创建 Legacy Cover 迁移 Job。
     */
    @Transactional
    public SysOpsJob createLegacyCoverMigrationJob() {
        List<Asset> assetsWithCovers = findAssetsWithLegacyCovers();

        Map<String, Object> payload = Map.of("type", "LEGACY_COVER_MIGRATION");
        SysOpsJob job = SysOpsJob.builder()
                .jobType(JOB_TYPE_LEGACY_COVER)
                .status(OpsJobStatus.PENDING.name())
                .payload(payload)
                .build();

        List<SysOpsTask> tasks = new ArrayList<>();
        for (Asset asset : assetsWithCovers) {
            tasks.add(SysOpsTask.builder()
                    .job(job)
                    .taskKey(asset.getId().toString())
                    .status(OpsTaskStatus.PENDING.name())
                    .payload(Map.of("assetId", asset.getId().toString()))
                    .build());
        }

        job.setTotalCount(tasks.size());
        if (tasks.isEmpty()) {
            job.setStatus(OpsJobStatus.COMPLETED.name());
        }
        job = jobRepository.save(job);
        taskRepository.saveAll(tasks);

        log.info("[SysOps] Created LEGACY_COVER_MIGRATION job {}, {} tasks", job.getId(), tasks.size());
        return job;
    }

    // ═══════════════════════════════════════
    //  Job 控制：暂停 / 恢复 / 取消
    // ═══════════════════════════════════════

    @Transactional
    public void pauseJob(UUID jobId) {
        SysOpsJob job = jobRepository.findById(jobId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Job not found: " + jobId));
        if (!OpsJobStatus.RUNNING.name().equals(job.getStatus())) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Job is not running: " + job.getStatus());
        }
        job.setStatus(OpsJobStatus.PAUSED.name());
        jobRepository.save(job);
        log.info("[SysOps] Job {} paused", jobId);
    }

    @Transactional
    public void resumeJob(UUID jobId) {
        SysOpsJob job = jobRepository.findById(jobId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Job not found: " + jobId));
        if (!OpsJobStatus.PAUSED.name().equals(job.getStatus())) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Job is not paused: " + job.getStatus());
        }
        job.setStatus(OpsJobStatus.RUNNING.name());
        jobRepository.save(job);
        log.info("[SysOps] Job {} resumed", jobId);

        // 恢复后继续执行未完成的 task
        executeJobAsync(jobId);
    }

    @Transactional
    public void cancelJob(UUID jobId) {
        SysOpsJob job = jobRepository.findById(jobId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Job not found: " + jobId));
        if (OpsJobStatus.COMPLETED.name().equals(job.getStatus()) || OpsJobStatus.COMPLETED_WITH_ERRORS.name().equals(job.getStatus())
                || OpsJobStatus.FAILED.name().equals(job.getStatus()) || OpsJobStatus.CANCELLED.name().equals(job.getStatus())) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Job cannot be cancelled: " + job.getStatus());
        }
        job.setStatus(OpsJobStatus.CANCELLED.name());
        jobRepository.save(job);

        // 批量取消所有 PENDING task
        taskRepository.cancelPendingTasksByJobId(jobId);

        log.info("[SysOps] Job {} cancelled, pending tasks marked CANCELLED", jobId);
    }

    // ═══════════════════════════════════════
    //  Job 执行
    // ═══════════════════════════════════════

    /**
     * 异步执行 Job（即时触发）。
     */
    @Async
    public void executeJobAsync(UUID jobId) {
        executeJob(jobId);
    }

    /**
     * 执行 Job（逐个处理子任务，每个子任务独立事务）。
     * 执行循环中检查 Job 状态，支持暂停/取消。
     */
    public void executeJob(UUID jobId) {
        SysOpsJob job = jobRepository.findById(jobId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Job not found: " + jobId));

        if (!OpsJobStatus.PENDING.name().equals(job.getStatus()) && !OpsJobStatus.RUNNING.name().equals(job.getStatus())) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Job already completed: " + job.getStatus());
        }

        job.setStatus(OpsJobStatus.RUNNING.name());
        jobRepository.save(job);

        // 逐个处理子任务
        List<SysOpsTask> tasks = taskRepository.findByJobId(jobId);
        for (SysOpsTask task : tasks) {
            // 每处理一个 task 前检查 Job 状态
            SysOpsJob currentJob = jobRepository.findById(jobId).orElseThrow();
            if (OpsJobStatus.PAUSED.name().equals(currentJob.getStatus())) {
                log.info("[SysOps] Job {} paused, stopping task dispatch", jobId);
                return;
            }
            if (OpsJobStatus.CANCELLED.name().equals(currentJob.getStatus())) {
                log.info("[SysOps] Job {} cancelled, stopping task dispatch", jobId);
                return;
            }

            if (OpsTaskStatus.PENDING.name().equals(task.getStatus()) || OpsTaskStatus.FAILED.name().equals(task.getStatus())) {
                try {
                    // 传入取消检查 Supplier
                    Supplier<Boolean> isCancelled = () -> {
                        SysOpsJob j = jobRepository.findById(jobId).orElse(null);
                        return j == null || OpsJobStatus.CANCELLED.name().equals(j.getStatus()) || OpsJobStatus.PAUSED.name().equals(j.getStatus());
                    };
                    executeTaskInNewTransaction(task.getId(), isCancelled);
                } catch (Exception e) {
                    log.error("[SysOps] Task {} failed: {}", task.getId(), e.getMessage(), e);
                }
            }
        }

        // 更新 Job 统计
        updateJobStats(jobId);
    }

    /**
     * 在独立事务中执行单个子任务。
     */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void executeTaskInNewTransaction(UUID taskId, Supplier<Boolean> isCancelled) {
        SysOpsTask task = taskRepository.findById(taskId)
                .orElseThrow(() -> new IllegalArgumentException("Task not found: " + taskId));

        try {
            task.setStatus(OpsTaskStatus.RUNNING.name());
            taskRepository.save(task);

            Map<String, Object> payload = task.getPayload();
            String targetTable = payload != null ? (String) payload.get("targetTable") : null;

            if ("asset_attachments".equals(targetTable) || "asset_files".equals(targetTable)) {
                executeStorageMigrateTask(task, payload, isCancelled);
            } else {
                executeLegacyCoverTask(task, payload);
            }

            task.setStatus(OpsTaskStatus.COMPLETED.name());
            task.setFinishedAt(LocalDateTime.now());
            taskRepository.save(task);

            // 通知 WS：task 完成，推送容量变化
            opsEventPublisher.onTaskCompleted(task.getJob().getId(), task.getId());

        } catch (Exception e) {
            String msg = e.getMessage() != null ? e.getMessage().substring(0, Math.min(e.getMessage().length(), 500)) : "Unknown error";
            task.setStatus(OpsTaskStatus.FAILED.name());
            task.setErrorMessage(msg);
            task.setFinishedAt(LocalDateTime.now());
            taskRepository.save(task);
            throw e;
        }
    }

    /**
     * 重试一个失败的任务。
     */
    @Transactional
    public void retryTask(UUID taskId) {
        SysOpsTask task = taskRepository.findById(taskId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Task not found: " + taskId));
        task.setStatus(OpsTaskStatus.PENDING.name());
        task.setErrorMessage(null);
        taskRepository.save(task);
    }

    // ═══════════════════════════════════════
    //  存储迁移：4 步幂等操作（完整版）
    // ═══════════════════════════════════════

    private void executeStorageMigrateTask(SysOpsTask task, Map<String, Object> payload, Supplier<Boolean> isCancelled) {
        String targetTable = (String) payload.get("targetTable");
        String fileIdStr = (String) payload.get("fileId");
        String relativePath = (String) payload.getOrDefault("relativePath", "");
        String sourceNodeIdStr = (String) payload.get("sourceNodeId");
        String targetNodeIdStr = (String) payload.get("targetNodeId");

        if (sourceNodeIdStr == null || targetNodeIdStr == null || fileIdStr == null) {
            throw new IllegalArgumentException("Missing required fields in payload");
        }

        UUID fileId = UUID.fromString(fileIdStr);
        UUID sourceNodeId = UUID.fromString(sourceNodeIdStr);
        UUID targetNodeId = UUID.fromString(targetNodeIdStr);

        StorageNode sourceNode = storageNodeRepository.findById(sourceNodeId)
                .orElseThrow(() -> new IllegalArgumentException("Source node not found: " + sourceNodeIdStr));
        StorageNode targetNode = storageNodeRepository.findById(targetNodeId)
                .orElseThrow(() -> new IllegalArgumentException("Target node not found: " + targetNodeIdStr));

        String sourcePath = com.unifiedmedia.cms.pipeline.storage.StoragePaths.resource(sourceNode, relativePath);
        Object destination = payload.get("targetDirectory");
        if (!(destination instanceof String directory) || directory.isBlank()) throw new IllegalStateException("迁移任务必须指定目标目录");
        String targetPath = com.unifiedmedia.cms.pipeline.storage.StoragePaths.join(targetNode, directory,
                com.unifiedmedia.cms.pipeline.executor.strategies.VfsFileUtils.extractFileName(relativePath));

        // Step 1: 物理 Copy（带中断检查）
        log.info("[SysOps] Step 1/3: Copying '{}' from '{}' to '{}'",
                relativePath, sourceNode.getName(), targetNode.getName());

        Path sourceFilePath = Path.of(sourcePath);
        Path targetFilePath = Path.of(targetPath);

        if (!Files.exists(sourceFilePath)) {
            throw new IllegalStateException("Source file not found: " + sourcePath);
        }

        // 创建目标目录
        Path targetDir = targetFilePath.getParent();
        if (targetDir != null && !Files.exists(targetDir)) {
            try { Files.createDirectories(targetDir); } catch (IOException e) {
                throw new RuntimeException("Failed to create target directory: " + targetDir, e);
            }
        }

        // 幂等：如果目标已存在且大小一致则跳过
        if (Files.exists(targetFilePath)) {
            try {
                long sourceSize = Files.size(sourceFilePath);
                long targetSize = Files.size(targetFilePath);
                if (sourceSize == targetSize) {
                    log.info("[SysOps] Target already exists with same size, skipping copy: {}", targetPath);
                } else {
                    // 大小不一致，可能是残缺文件，删除后重新拷贝
                    Files.delete(targetFilePath);
                    copyWithInterruptCheck(sourceFilePath, targetFilePath, isCancelled);
                }
            } catch (IOException e) {
                throw new RuntimeException("Failed to check target file: " + targetPath, e);
            }
        } else {
            try {
                copyWithInterruptCheck(sourceFilePath, targetFilePath, isCancelled);
            } catch (IOException e) {
                throw new RuntimeException(e);
            }
        }

        // Step 2: DB 原子切换
        log.info("[SysOps] Step 2/3: Switching DB pointer for {} {}", targetTable, fileId);
        if ("asset_attachments".equals(targetTable)) {
            attachmentRepository.updateStorageNodeId(fileId, targetNodeId);
        } else if ("asset_files".equals(targetTable)) {
            assetFileRepository.updateStorageNodeId(fileId, targetNodeId);
        }

        // Step 3: 源文件入 trash（不直接删除，避免物理删除失败回滚事务）
        log.info("[SysOps] Step 3/3: Moving source file to trash: {}", sourcePath);
        if (!trashFileRepository.existsByFilePathAndStatus(sourcePath, TRASH_STATUS_PENDING)) {
            try {
                long fileSize = Files.size(sourceFilePath);
                TrashFile trash = TrashFile.builder()
                        .storageNode(sourceNode)
                        .filePath(sourcePath)
                        .fileSize(fileSize)
                        .source(TRASH_SOURCE_MIGRATION)
                        .status(TRASH_STATUS_PENDING)
                        .build();
                trashFileRepository.save(trash);
            } catch (IOException e) {
                log.warn("[SysOps] Failed to get file size for trash record: {}", sourcePath, e);
                TrashFile trash = TrashFile.builder()
                        .storageNode(sourceNode)
                        .filePath(sourcePath)
                        .fileSize(0L)
                        .source(TRASH_SOURCE_MIGRATION)
                        .status(TRASH_STATUS_PENDING)
                        .build();
                trashFileRepository.save(trash);
            }
        }

        log.info("[SysOps] Migration task completed: {} → {}", sourcePath, targetPath);
    }

    /**
     * 带中断检查的文件拷贝。
     * 在每次 buffer 读取后检查取消标志，一旦取消立即中断并清理残缺文件。
     */
    private void copyWithInterruptCheck(Path source, Path target, Supplier<Boolean> isCancelled) throws IOException {
        try (InputStream in = new BufferedInputStream(Files.newInputStream(source));
             OutputStream out = new BufferedOutputStream(Files.newOutputStream(target))) {
            byte[] buffer = new byte[COPY_BUFFER_SIZE];
            int bytesRead;
            while ((bytesRead = in.read(buffer)) != -1) {
                if (isCancelled.get()) {
                    // 中断！关闭流，删除残缺文件
                    out.close();
                    in.close();
                    Files.deleteIfExists(target);
                    log.warn("[SysOps] Copy cancelled, partial file deleted: {}", target);
                    throw new IOException("Copy cancelled by user, partial file deleted: " + target);
                }
                out.write(buffer, 0, bytesRead);
            }
        }
        log.debug("[SysOps] File copied: {} → {}", source, target);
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
        log.info("[SysOps] Legacy cover migration for asset {} (not yet implemented)", assetId);
    }

    // ═══════════════════════════════════════
    //  定时任务
    // ═══════════════════════════════════════

    /**
     * 定时 GC：每天凌晨 3 点清理 trash_files。
     */
    @org.springframework.scheduling.annotation.Scheduled(cron = "0 0 3 * * ?")
    public void scheduledTrashCleanup() {
        int deleted=0,failed=0;
        // Stable keyset pagination avoids skipped rows while successful entries leave PENDING.
        java.util.UUID after=new java.util.UUID(0,0);
        while(true) {
            var ids=trashFileRepository.pendingAfter(after,100);
            if(ids.isEmpty())break;
            for(var id:ids)try{if(reclamation.reclaim(id))deleted++;}catch(RuntimeException failure){failed++;}
            after=ids.get(ids.size()-1);
        }
        log.info("资源回收完成：删除={}，失败={}",deleted,failed);
    }

    /**
     * 定时兜底扫描：查找 PENDING 且超过 1 分钟未执行的 Job，自动触发。
     */
    @org.springframework.scheduling.annotation.Scheduled(fixedDelay = 30000)
    public void scanOrphanedJobs() {
        List<SysOpsJob> orphans = jobRepository.findOrphanedJobs(LocalDateTime.now().minusMinutes(1));
        for (SysOpsJob job : orphans) {
            log.info("[SysOps] Found orphaned job {}, triggering execution", job.getId());
            try {
                executeJobAsync(job.getId());
            } catch (Exception e) {
                log.error("[SysOps] Failed to trigger orphaned job {}", job.getId(), e);
            }
        }
    }

    // ═══════════════════════════════════════
    //  辅助方法
    // ═══════════════════════════════════════

    private void updateJobStats(UUID jobId) {
        SysOpsJob job = jobRepository.findById(jobId).orElseThrow();
        List<SysOpsTask> tasks = taskRepository.findByJobId(jobId);

        int total = tasks.size();
        long success = tasks.stream().filter(t -> OpsTaskStatus.COMPLETED.name().equals(t.getStatus())).count();
        long failed = tasks.stream().filter(t -> OpsTaskStatus.FAILED.name().equals(t.getStatus())).count();
        long cancelled = tasks.stream().filter(t -> OpsTaskStatus.CANCELLED.name().equals(t.getStatus())).count();

        job.setSuccessCount((int) success);
        job.setFailedCount((int) failed);

        // 判断 Job 是否完成
        long done = success + failed + cancelled;
        if (done == total && total > 0) {
            if (cancelled == total) {
                job.setStatus(OpsJobStatus.CANCELLED.name());
            } else if (failed == 0 && cancelled == 0) {
                job.setStatus(OpsJobStatus.COMPLETED.name());
            } else if (success == 0) {
                job.setStatus(OpsJobStatus.FAILED.name());
            } else {
                job.setStatus(OpsJobStatus.COMPLETED_WITH_ERRORS.name());
            }
            job.setFinishedAt(LocalDateTime.now());
        }

        jobRepository.save(job);
        log.info("[SysOps] Job {} stats: total={}, success={}, failed={}, cancelled={}", jobId, total, success, failed, cancelled);

        // Job 完成后解除源节点的维护状态
        if (job.getPayload() != null && JOB_TYPE_STORAGE_MIGRATE.equals(job.getJobType())
                && (OpsJobStatus.COMPLETED.name().equals(job.getStatus()) || OpsJobStatus.COMPLETED_WITH_ERRORS.name().equals(job.getStatus())
                    || OpsJobStatus.FAILED.name().equals(job.getStatus()) || OpsJobStatus.CANCELLED.name().equals(job.getStatus()))) {
            String sourceNodeIdStr = (String) job.getPayload().get("sourceNodeId");
            if (sourceNodeIdStr != null) {
                try {
                    StorageNode sourceNode = storageNodeRepository.findById(UUID.fromString(sourceNodeIdStr)).orElse(null);
                    if (sourceNode != null && Boolean.TRUE.equals(sourceNode.getIsMaintaining())) {
                        sourceNode.setIsMaintaining(false);
                        storageNodeRepository.save(sourceNode);
                        log.info("[SysOps] Released isMaintaining for source node {}", sourceNode.getName());
                    }
                } catch (Exception e) {
                    log.warn("[SysOps] Failed to release isMaintaining for source node {}", sourceNodeIdStr, e);
                }
            }
        }
    }


    private List<Asset> findAssetsWithLegacyCovers() {
        // TODO: 实现
        return List.of();
    }
}
