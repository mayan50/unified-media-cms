package com.unifiedmedia.cms.pipeline.schedule;

import com.unifiedmedia.cms.entity.PipelineTask;
import com.unifiedmedia.cms.entity.PipelineRunStatus;
import com.unifiedmedia.cms.pipeline.storage.StorageAdapterRegistry;
import com.unifiedmedia.cms.repository.PipelineRunRepository;
import com.unifiedmedia.cms.repository.PipelineTaskRepository;
import com.unifiedmedia.cms.repository.StorageNodeRepository;
import com.unifiedmedia.cms.service.PipelineJobService;
import com.unifiedmedia.cms.storage.spi.StorageProviderException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.sql.Timestamp;
import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * 远端存储明确限流后的持久化冷却与自动续跑服务。
 *
 * <p>核心契约：
 * <ul>
 *   <li>仅在明确限流（{@link StorageProviderException.Code#RATE_LIMITED}）时沿原任务持久化恢复时点、
 *       受影响账号范围（如 {@code CLOUD115:<accountId>}）与已完成阶段；超时、鉴权失效、无证据 403/405 均不入表；</li>
 *   <li>工作线程在记账后立即释放，不在限流冷却期内挂起线程；</li>
 *   <li>仅暂停受影响账号的远端步骤，其他账号与本地任务不受影响；</li>
 *   <li>服务重启后通过数据库记录继续等待，并在到期后自动从原任务未完成阶段续跑（复用已保存正文与发布凭据）。</li>
 * </ul>
 */
@Service
public class RateLimitCooldownResumeService {

    private static final Logger log = LoggerFactory.getLogger(RateLimitCooldownResumeService.class);
    static final long MIN_COOLDOWN_SECONDS = 60L;
    static final long MAX_COOLDOWN_SECONDS = 7200L;

    public record CooldownRecord(UUID id, UUID taskId, UUID runId, String accountScope,
                                 Instant resumeAfter, String completedStage, String reason, String status) {}

    private final JdbcTemplate jdbc;
    private final PipelineTaskRepository tasks;
    private final PipelineRunRepository runs;
    private final StorageNodeRepository nodes;
    private final StorageAdapterRegistry adapters;
    private final ObjectProvider<PipelineJobService> jobServiceProvider;
    private volatile Clock clock = Clock.systemUTC();

    public RateLimitCooldownResumeService(
            JdbcTemplate jdbc,
            PipelineTaskRepository tasks,
            PipelineRunRepository runs,
            StorageNodeRepository nodes,
            StorageAdapterRegistry adapters,
            ObjectProvider<PipelineJobService> jobServiceProvider) {
        this.jdbc = jdbc;
        this.tasks = tasks;
        this.runs = runs;
        this.nodes = nodes;
        this.adapters = adapters;
        this.jobServiceProvider = jobServiceProvider;
    }

    /** 仅测试注入受控时钟使用。 */
    void setClockForTest(Clock clock) {
        this.clock = clock == null ? Clock.systemUTC() : clock;
    }

    /** 从异常链中提取明确的限流异常；非明确限流（超时/鉴权/403 拒绝等）返回 empty。 */
    public static Optional<StorageProviderException> findExplicitRateLimit(Throwable failure) {
        for (Throwable cur = failure; cur != null; cur = cur.getCause()) {
            if (cur instanceof StorageProviderException spe) {
                return spe.code() == StorageProviderException.Code.RATE_LIMITED
                        ? Optional.of(spe)
                        : Optional.empty();
            }
        }
        return Optional.empty();
    }

    /** 解析受影响的账号范围（如 CLOUD115:12345），优先使用适配器写入配额身份以实现同账号跨节点共享冷却。 */
    public String resolveAccountScope(UUID storageNodeId) {
        if (storageNodeId == null) return "storage:unknown";
        var node = nodes.findById(storageNodeId).orElse(null);
        if (node == null) return "node:" + storageNodeId;
        try {
            var adapter = adapters.getAdapter(node.getProviderType());
            String identity = adapter.writeQuotaIdentity(node);
            if (identity != null && !identity.isBlank()) return identity;
        } catch (RuntimeException ignored) {
            // 适配器不可用时回退节点粒度
        }
        return "node:" + storageNodeId;
    }

    /** 计算可信恢复时刻：优先采用服务端 Retry-After，保护下限 60s、上限 7200s。 */
    public Instant computeResumeAfter(StorageProviderException rateLimit) {
        long requested = rateLimit == null ? 0L : rateLimit.retryAfterSeconds();
        long seconds = Math.min(MAX_COOLDOWN_SECONDS, Math.max(MIN_COOLDOWN_SECONDS, requested));
        return clock.instant().plusSeconds(seconds);
    }

    /** 在独立事务内沿原任务持久化限流冷却与已完成阶段，释放工作线程。 */
    @Transactional
    public CooldownRecord recordCooldown(
            UUID taskId, UUID runId, String accountScope,
            Instant resumeAfter, String completedStage, String reason) {
        String scope = (accountScope == null || accountScope.isBlank()) ? "storage:unknown" : accountScope;
        String stage = (completedStage == null || completedStage.isBlank()) ? "UNKNOWN" : completedStage;
        Instant now = clock.instant();
        // 替换该任务旧的 WAITING 记录（幂等更新恢复时点）
        jdbc.update("UPDATE rate_limit_cooldown_resumes SET status='CANCELLED', updated_at=? WHERE task_id=? AND status='WAITING'",
                Timestamp.from(now), taskId);
        UUID id = UUID.randomUUID();
        jdbc.update("""
                INSERT INTO rate_limit_cooldown_resumes
                    (id, task_id, run_id, account_scope, resume_after, completed_stage, reason, status, created_at, updated_at)
                VALUES (?, ?, ?, ?, ?, ?, ?, 'WAITING', ?, ?)
                """,
                id, taskId, runId, scope, Timestamp.from(resumeAfter), stage, reason, Timestamp.from(now), Timestamp.from(now));
        log.info("[RateLimitCooldown] 已持久化限流冷却并释放工作线程: taskId={}, runId={}, accountScope={}, stage={}, resumeAfter={}",
                taskId, runId, scope, stage, resumeAfter);
        return new CooldownRecord(id, taskId, runId, scope, resumeAfter, stage, reason, "WAITING");
    }

    /** 查询受影响账号当前尚未到期的持久化冷却截止时刻（供写入闸门跨重启沿用）。 */
    public Instant persistedBlockedUntil(String accountScope, Instant now) {
        if (accountScope == null || accountScope.isBlank()) return null;
        Instant checkAt = now == null ? clock.instant() : now;
        try {
            Timestamp maxUntil = jdbc.queryForObject("""
                    SELECT MAX(resume_after) FROM rate_limit_cooldown_resumes
                    WHERE status = 'WAITING' AND account_scope = ? AND resume_after > ?
                    """, Timestamp.class, accountScope, Timestamp.from(checkAt));
            return maxUntil == null ? null : maxUntil.toInstant();
        } catch (RuntimeException unavailable) {
            return null;
        }
    }

    /** 查询指定任务当前等待中的持久化冷却记录。 */
    public Optional<CooldownRecord> findWaitingForTask(UUID taskId) {
        var rows = jdbc.query("""
                SELECT id, task_id, run_id, account_scope, resume_after, completed_stage, reason, status
                FROM rate_limit_cooldown_resumes
                WHERE task_id = ? AND status = 'WAITING'
                ORDER BY created_at DESC LIMIT 1
                """, (rs, idx) -> new CooldownRecord(
                rs.getObject(1, UUID.class),
                rs.getObject(2, UUID.class),
                rs.getObject(3, UUID.class),
                rs.getString(4),
                rs.getTimestamp(5).toInstant(),
                rs.getString(6),
                rs.getString(7),
                rs.getString(8)), taskId);
        return rows.isEmpty() ? Optional.empty() : Optional.of(rows.get(0));
    }

    /** 取消运行或任务已完成/人工重试时关闭未触发的冷却续跑。 */
    @Transactional
    public int cancelForRun(UUID runId) {
        return jdbc.update("UPDATE rate_limit_cooldown_resumes SET status='CANCELLED', updated_at=? WHERE run_id=? AND status='WAITING'",
                Timestamp.from(clock.instant()), runId);
    }

    @Transactional
    public int clearForTask(UUID taskId) {
        return jdbc.update("UPDATE rate_limit_cooldown_resumes SET status='CANCELLED', updated_at=? WHERE task_id=? AND status='WAITING'",
                Timestamp.from(clock.instant()), taskId);
    }

    /** 定时扫描到期的持久化冷却记录并自动沿原任务续跑（重启后同样生效）。 */
    @Scheduled(fixedDelayString = "${cms.schedule.cooldown-resume-poll-millis:5000}",
               initialDelayString = "${cms.schedule.cooldown-resume-poll-millis:5000}")
    public int dispatchDueResumes() {
        Instant now = clock.instant();
        List<CooldownRecord> due;
        try {
            due = jdbc.query("""
                    SELECT id, task_id, run_id, account_scope, resume_after, completed_stage, reason, status
                    FROM rate_limit_cooldown_resumes
                    WHERE status = 'WAITING' AND resume_after <= ?
                    ORDER BY resume_after ASC
                    LIMIT 20
                    """, (rs, idx) -> new CooldownRecord(
                    rs.getObject(1, UUID.class),
                    rs.getObject(2, UUID.class),
                    rs.getObject(3, UUID.class),
                    rs.getString(4),
                    rs.getTimestamp(5).toInstant(),
                    rs.getString(6),
                    rs.getString(7),
                    rs.getString(8)), Timestamp.from(now));
        } catch (RuntimeException unavailable) {
            return 0;
        }
        int dispatched = 0;
        var jobService = jobServiceProvider.getIfAvailable();
        if (jobService == null) return 0;
        for (var record : due) {
            int claimed = jdbc.update("""
                    UPDATE rate_limit_cooldown_resumes
                    SET status = 'DISPATCHED', updated_at = ?
                    WHERE id = ? AND status = 'WAITING'
                    """, Timestamp.from(now), record.id());
            if (claimed != 1) continue;
            var run = runs.findById(record.runId()).orElse(null);
            PipelineTask task = tasks.findById(record.taskId()).orElse(null);
            if (run == null || task == null
                    || run.getStatus() == PipelineRunStatus.CANCELLED
                    || run.getStatus() == PipelineRunStatus.CANCELLING
                    || !"FAILED".equals(task.getStatus())) {
                jdbc.update("UPDATE rate_limit_cooldown_resumes SET status='CANCELLED', updated_at=? WHERE id=?",
                        Timestamp.from(clock.instant()), record.id());
                continue;
            }
            try {
                log.info("[RateLimitCooldown] 冷却到期自动续跑原任务: taskId={}, runId={}, accountScope={}, completedStage={}",
                        record.taskId(), record.runId(), record.accountScope(), record.completedStage());
                jobService.retryTask(record.taskId(), record.runId());
                dispatched++;
            } catch (RuntimeException failure) {
                log.warn("[RateLimitCooldown] 自动续跑原任务失败: taskId={}, runId={}, err={}",
                        record.taskId(), record.runId(), failure.getMessage());
            }
        }
        return dispatched;
    }
}
