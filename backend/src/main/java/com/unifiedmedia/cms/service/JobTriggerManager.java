package com.unifiedmedia.cms.service;

import com.unifiedmedia.cms.entity.PipelineJob;
import com.unifiedmedia.cms.entity.PipelineRun;
import com.unifiedmedia.cms.entity.RunTriggerType;
import com.unifiedmedia.cms.entity.StorageNode;
import com.unifiedmedia.cms.pipeline.core.VfsFile;
import com.unifiedmedia.cms.pipeline.engine.JobSourceScanner;
import com.unifiedmedia.cms.repository.PipelineJobRepository;
import com.unifiedmedia.cms.repository.StorageNodeRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.scheduling.support.CronExpression;
import org.springframework.stereotype.Component;

import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 作业触发器管理器 — 统一管理 CRON / INTERVAL / WATCH 三种触发模式的生命周期。
 * <p>
 * 核心机制：
 * - 使用 Spring @Scheduled 固定间隔扫描需要触发的 Job
 * - CRON：解析 cronExpression，判断是否到达触发时间
 * - INTERVAL：根据 intervalSeconds + lastTriggeredAt 判断
 * - WATCH+POLL：轮询 FileSourceNode 的 sourcePath，快照比对检测文件变化
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class JobTriggerManager {

    private final PipelineJobRepository jobRepository;
    private final PipelineJobService jobService;
    private final com.unifiedmedia.cms.pipeline.run.PipelineRunService runService;
    private final com.unifiedmedia.cms.pipeline.run.PipelineRunExecutor runExecutor;
    private final org.springframework.transaction.support.TransactionTemplate triggerTxTemplate;
    private final StorageNodeRepository storageNodeRepository;
    private final JobSourceScanner sourceScanner;

    /** Job 的快照缓存：jobId → {path → {mtime, size}} */
    private final Map<UUID, Map<String, FileSnapshot>> snapshotCache = new ConcurrentHashMap<>();

    /** 上次触发时间缓存：jobId → lastTriggeredAt */
    private final Map<UUID, Instant> lastTriggerCache = new ConcurrentHashMap<>();

    /**
     * 每 10 秒扫描一次需要触发的 Job。
     * 扫描条件：triggerEnabled=true 且 triggerMode != MANUAL 的 Job。
     * <p>
     * DEV-03 Run 语义：
     * - 不再先 reset Job（绝不删除上次任务/日志）；
     * - 触发即创建 triggerType=CRON/INTERVAL/WATCH 的新 Run；
     * - 已有活跃 Run 时本轮跳过并记录日志；
     * - lastTriggeredAt 只在 Run 成功创建后更新（创建失败/冲突不提前更新）。
     */
    @Scheduled(fixedDelay = 10000, initialDelay = 30000)
    public void scanAndTrigger() {
        List<PipelineJob> allTriggeredJobs = jobRepository.findByTriggerEnabledTrueAndTriggerModeNot("MANUAL");
        if (allTriggeredJobs.isEmpty()) return;

        Instant now = Instant.now();
        for (PipelineJob job : allTriggeredJobs) {
            try {
                String mode = job.getTriggerMode();
                RunTriggerType triggerType = switch (mode) {
                    case "CRON" -> RunTriggerType.CRON;
                    case "INTERVAL" -> RunTriggerType.INTERVAL;
                    case "WATCH" -> RunTriggerType.WATCH;
                    default -> null;
                };
                if (triggerType == null) continue;
                boolean shouldTrigger = switch (mode) {
                    case "CRON" -> checkCronTrigger(job, now);
                    case "INTERVAL" -> checkIntervalTrigger(job, now);
                    case "WATCH" -> checkWatchTrigger(job, now);
                    default -> false;
                };
                if (shouldTrigger) {
                    // 已有活跃 Run → 本轮跳过（不 reset、不删除上一次任务）
                    if (runService.hasActiveRun(job.getId())) {
                        log.info("[JobTriggerManager] Job {} trigger skipped: active run exists (mode={})", job.getId(), mode);
                        continue;
                    }
                    log.info("[JobTriggerManager] Triggering job {} (mode={})", job.getId(), mode);
                    PipelineRun run;
                    try {
                        run = jobService.startRun(job.getId(), triggerType);
                    } catch (Exception e) {
                        // 创建失败（冲突等）→ 不更新 lastTriggeredAt，下轮重试
                        log.warn("[JobTriggerManager] Failed to create run for job {}: {}", job.getId(), e.getMessage());
                        continue;
                    }
                    // Run 创建成功后才更新 lastTriggeredAt（定向更新，不覆盖并发写入的状态投影）
                    triggerTxTemplate.executeWithoutResult(tx ->
                            jobRepository.updateLastTriggeredAt(job.getId(), now));
                    lastTriggerCache.put(job.getId(), now);
                    // 事务已提交（startRun 返回即提交），统一派发入口异步执行该 Run：
                    // 提交被拒时 Run 由 dispatch 终结（FAILED），下一次调度允许重新触发
                    boolean submitted = runExecutor.dispatch("scheduler", run.getId(), null,
                            () -> runExecutor.executeRun(run.getId()));
                    if (!submitted) {
                        log.error("[JobTriggerManager] Run {} dispatch rejected — run finalized as FAILED, will retry next cycle", run.getId());
                    }
                }
            } catch (Exception e) {
                log.error("[JobTriggerManager] Error checking job {}: {}", job.getId(), e.getMessage(), e);
            }
        }
    }

    // ==================== CRON ====================

    private boolean checkCronTrigger(PipelineJob job, Instant now) {
        String cron = job.getCronExpression();
        if (cron == null || cron.isBlank()) return false;

        try {
            CronExpression cronExpr = CronExpression.parse(cron);
            LocalDateTime nowLdt = LocalDateTime.ofInstant(now, ZoneId.systemDefault());
            Instant lastTriggered = job.getLastTriggeredAt();

            if (lastTriggered == null) {
                // 从未触发过：计算下次触发时间
                LocalDateTime nextTrigger = cronExpr.next(nowLdt.minusSeconds(1));
                if (nextTrigger == null) return false;
                Instant nextInstant = nextTrigger.atZone(ZoneId.systemDefault()).toInstant();
                return !nextInstant.isAfter(now);
            }
            // 已触发过：看是否过了下一个触发点
            LocalDateTime lastLdt = LocalDateTime.ofInstant(lastTriggered, ZoneId.systemDefault());
            LocalDateTime nextTrigger = cronExpr.next(lastLdt);
            if (nextTrigger == null) return false;
            Instant nextInstant = nextTrigger.atZone(ZoneId.systemDefault()).toInstant();
            return !nextInstant.isAfter(now);
        } catch (IllegalArgumentException e) {
            log.warn("[JobTriggerManager] Invalid cron expression for job {}: {}", job.getId(), cron);
            return false;
        }
    }

    // ==================== INTERVAL ====================

    private boolean checkIntervalTrigger(PipelineJob job, Instant now) {
        Integer interval = job.getIntervalSeconds();
        if (interval == null || interval <= 0) return false;

        Instant lastTriggered = job.getLastTriggeredAt();
        if (lastTriggered == null) {
            // 从未触发过，立即触发
            return true;
        }
        // 判断是否超过间隔
        return now.isAfter(lastTriggered.plusSeconds(interval));
    }

    // ==================== WATCH ====================

    private boolean checkWatchTrigger(PipelineJob job, Instant now) {
        Integer interval = job.getIntervalSeconds();
        if (interval == null || interval <= 0) return false;

        // 间隔检查：避免频繁轮询
        Instant lastTriggered = job.getLastTriggeredAt();
        if (lastTriggered != null && now.isBefore(lastTriggered.plusSeconds(interval))) {
            return false;
        }

        // 获取 FileSourceNode 的 sourcePath
        SourcePathInfo sourcePath = resolveSourcePath(job);
        if (sourcePath == null || sourcePath.storageNodeId == null || sourcePath.path == null) {
            log.debug("[JobTriggerManager] Job {} has no valid sourcePath for WATCH", job.getId());
            return false;
        }

        StorageNode storageNode = storageNodeRepository.findById(sourcePath.storageNodeId).orElse(null);
        if (storageNode == null) return false;

        // 扫描文件列表
        List<VfsFile> files;
        try {
            files = sourceScanner.scanFiles(storageNode, sourcePath.path);
        } catch (Exception e) {
            log.warn("[JobTriggerManager] Failed to scan source path for job {}: {}", job.getId(), e.getMessage());
            return false;
        }

        // 构建新快照
        Map<String, FileSnapshot> newSnapshot = new LinkedHashMap<>();
        for (VfsFile f : files) {
            String key = f.getRemotePath();
            newSnapshot.put(key, new FileSnapshot(
                    f.getLastModifiedTime() != null ? f.getLastModifiedTime() : 0L,
                    f.getSize() != null ? f.getSize() : 0L
            ));
        }

        // 比对快照
        Map<String, FileSnapshot> oldSnapshot = snapshotCache.get(job.getId());
        boolean hasChanges = hasDiff(oldSnapshot, newSnapshot);

        // 更新快照
        snapshotCache.put(job.getId(), newSnapshot);

        // 如果有变化，更新 triggerConfig 中的 snapshot
        if (hasChanges && job.getTriggerConfig() != null) {
            try {
                Map<String, Object> config = new LinkedHashMap<>(job.getTriggerConfig());
                Map<String, Object> snapshotMap = new LinkedHashMap<>();
                newSnapshot.forEach((path, snap) -> {
                    Map<String, Object> entry = new LinkedHashMap<>();
                    entry.put("mtime", snap.mtime);
                    entry.put("size", snap.size);
                    snapshotMap.put(path, entry);
                });
                config.put("snapshot", snapshotMap);
                job.setTriggerConfig(config);
                jobRepository.save(job);
            } catch (Exception e) {
                log.warn("[JobTriggerManager] Failed to update snapshot for job {}: {}", job.getId(), e.getMessage());
            }
        }

        // 首次扫描（无旧快照），不触发（只记录基线）
        if (oldSnapshot == null) {
            log.info("[JobTriggerManager] Initial snapshot recorded for job {}, {} files", job.getId(), newSnapshot.size());
            return false;
        }

        return hasChanges;
    }

    /**
     * 比对新旧快照，判断是否有文件新增或修改。
     */
    private boolean hasDiff(Map<String, FileSnapshot> oldSnapshot, Map<String, FileSnapshot> newSnapshot) {
        if (oldSnapshot == null || oldSnapshot.isEmpty()) return !newSnapshot.isEmpty();
        if (newSnapshot.size() > oldSnapshot.size()) return true; // 有新增文件

        // 检查新增或修改的文件
        for (Map.Entry<String, FileSnapshot> entry : newSnapshot.entrySet()) {
            FileSnapshot old = oldSnapshot.get(entry.getKey());
            if (old == null) return true; // 新增文件
            if (!old.equals(entry.getValue())) return true; // 文件有变化
        }
        return false;
    }

    /**
     * WATCH 监听源 = Job 配置的输入存储节点与输入路径（唯一权威）。
     * GRAPH-01B.1：不再解析图 JSON（不读 graphDefinition / FileSourceNode / sourcePath）——
     * 图内节点配置不是监听源；配置缺失时不触发（安全状态），绝不回退猜测图内节点。
     */
    private SourcePathInfo resolveSourcePath(PipelineJob job) {
        if (job.getInputStorageNodeId() == null || job.getInputPathText() == null
                || job.getInputPathText().isBlank()) {
            return null;
        }
        return new SourcePathInfo(job.getInputStorageNodeId(), job.getInputPathText());
    }

    /**
     * 清除 Job 的快照缓存（Job 删除时调用）
     */
    public void clearSnapshot(UUID jobId) {
        snapshotCache.remove(jobId);
        lastTriggerCache.remove(jobId);
    }

    // ==================== 内部数据类 ====================

    private record SourcePathInfo(UUID storageNodeId, String path) {}
    private record FileSnapshot(long mtime, long size) {}
}
