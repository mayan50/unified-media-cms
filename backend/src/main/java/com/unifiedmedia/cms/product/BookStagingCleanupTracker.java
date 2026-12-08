package com.unifiedmedia.cms.product;

import com.unifiedmedia.cms.pipeline.schedule.WorkScheduler;
import com.unifiedmedia.cms.pipeline.spi.TemporaryFileService;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.nio.file.Path;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 暂存输入副本清理与预算欠账追踪器（从 {@link BookTaskExecution} 拆出）。
 * <p>
 * 当输入副本清理失败时保留对应的共享暂存额度并登记欠账，
 * 由周期性重试（{@link #retryStagingCleanupDebt}）在文件真正删除后归还且仅归还一次，
 * 防止实占磁盘的残留副本绕过暂存预算。
 */
@Slf4j
@Component
public class BookStagingCleanupTracker {

    private final TemporaryFileService temporary;
    private final WorkScheduler scheduler;
    private final ConcurrentHashMap<String, Long> stagingCleanupDebt = new ConcurrentHashMap<>();

    public BookStagingCleanupTracker(TemporaryFileService temporary, WorkScheduler scheduler) {
        this.temporary = temporary;
        this.scheduler = scheduler;
    }

    /** capture 失败副本清理未成时登记欠账，返回是否已登记。 */
    public boolean holdCaptureCleanupDebt(Path leftOver, long accountedBytes) {
        if (accountedBytes <= 0 || leftOver == null) return false;
        stagingCleanupDebt.put(leftOver.toString(), accountedBytes);
        log.warn("[BookStagingCleanupTracker] capture 失败副本清理未成：暂存额度 {} 字节保留（{} 已登记欠账），待清理重试成功后归还",
                accountedBytes, leftOver);
        return true;
    }

    /**
     * 链条收口（含待裁决停链）：输入副本即取即还；工作文件仅终态释放，待裁决保留供续跑复用。
     * 输入副本清理失败时暂存额度不归还，登记欠账待清理重试。
     */
    public void release(BookSourceSnapshot.Captured captured,
                        UUID taskId,
                        String terminalStatus,
                        long accountedBytes,
                        boolean cleanupDebtHeld) {
        boolean inputCleaned = true;
        if (captured != null) {
            try {
                inputCleaned = captured.releaseFully();
            } catch (RuntimeException failure) {
                inputCleaned = false;
                log.warn("整理输入副本清理失败，保留登记供清理重试");
            }
            if (!inputCleaned && accountedBytes > 0) {
                stagingCleanupDebt.put(captured.file().getLocalPath(), accountedBytes);
                log.warn("[BookStagingCleanupTracker] 输入副本清理失败：暂存额度 {} 字节保留（路径已登记欠账），待清理重试成功后归还",
                        accountedBytes);
            }
        }
        if (taskId != null && Set.of("SUCCESS", "WARN", "CANCELLED", "SKIPPED").contains(Objects.toString(terminalStatus, ""))) {
            try {
                if (!temporary.releaseWorkspace(taskId).complete()) {
                    log.warn("整理工作文件保留登记，等待清理重试");
                }
            } catch (RuntimeException failure) {
                log.warn("整理工作文件清理失败，保留登记供清理重试");
            }
        }
        if ((inputCleaned && !cleanupDebtHeld) || accountedBytes == 0) {
            try {
                scheduler.releaseStaging(accountedBytes);
            } catch (RuntimeException failure) {
                log.warn("暂存额度归还失败", failure);
            }
        }
    }

    /** 逐条重试输入副本清理，删除完全成功即归还其暂存额度且仅一次。 */
    public int retryStagingCleanupDebt() {
        if (stagingCleanupDebt.isEmpty()) return 0;
        int returned = 0;
        for (var debt : stagingCleanupDebt.entrySet()) {
            try {
                if (!temporary.releaseFile(Path.of(debt.getKey())).complete()) continue;
                if (stagingCleanupDebt.remove(debt.getKey(), debt.getValue())) {
                    scheduler.releaseStaging(debt.getValue());
                    returned++;
                    log.info("[BookStagingCleanupTracker] 清理欠账归还：{} 字节（{}）", debt.getValue(), debt.getKey());
                }
            } catch (RuntimeException failure) {
                log.warn("清理欠账重试失败，保留待下轮", failure);
            }
        }
        return returned;
    }
}
