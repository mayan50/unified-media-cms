package com.unifiedmedia.cms.service;

import com.unifiedmedia.cms.entity.PipelineSourceArbitration;
import com.unifiedmedia.cms.entity.PipelineTask;
import com.unifiedmedia.cms.repository.PipelineSourceArbitrationRepository;
import com.unifiedmedia.cms.repository.PipelineTaskRepository;
import com.unifiedmedia.cms.security.SafeErrorSummaries;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Set;
import java.util.UUID;

/**
 * PLUGIN-03B 五：来源级裁决状态机（显式、类型化）。
 *
 * <ul>
 *   <li>{@link #recordPending} — provider 抛出裁决控制流时记录当前待裁决 sourceId；</li>
 *   <li>{@link #markResolved} — /scrape/apply 在同一事务内记录已解决来源；</li>
 *   <li>{@link #skipCurrent} / {@link #skipAll} — 显式跳过语义（枚举字段，不靠空值猜测）；</li>
 *   <li>{@link #resolvedSourceIds} / {@link #isSkipAll} — provider 恢复判断的
 *       通用来源执行契约输入（放在 provider 侧，绝不回到 Orchestrator 的 scraper 判断）。</li>
 * </ul>
 * fail closed：未知 sourceId、状态损坏、来源与待裁决不匹配一律抛出；
 * 取消中的 Run 拒绝 apply/skip/resume。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class SourceArbitrationService {

    // PLUGIN-03B.1 三.5：不维护固定插件来源白名单 —— markResolved/skipCurrent 以
    // "该 Task 是否存在对应 PENDING 行"为权威；recordPending 只做通用格式/长度校验。

    public static final String MODE_NONE = "NONE";
    public static final String MODE_SKIP_ALL = "SKIP_ALL";

    private final PipelineSourceArbitrationRepository repository;
    private final PipelineTaskRepository taskRepository;
    private final com.unifiedmedia.cms.repository.PipelineRunRepository runRepository;
    private final com.unifiedmedia.cms.service.SourceArbitrationCommandService commandService;

    /** sourceId 通用格式校验（非空、长度 ≤64、安全字符；不做来源白名单）。 */
    public void assertKnownSource(String sourceId) {
        if (sourceId == null || sourceId.isBlank() || sourceId.length() > 64
                || !sourceId.matches("[A-Za-z0-9_-]+")) {
            throw new IllegalArgumentException("非法来源 sourceId（拒绝处理）");
        }
    }

    /** 记录当前待裁决来源（委托原子命令；兼容既有查询/测试路径）。 */
    @Transactional
    public void recordPending(UUID taskId, UUID runId, String sourceId, String rawSummary) {
        commandService.recordPendingAndSuspend(taskId, runId, sourceId, rawSummary);
    }

    /**
     * apply：来源已人工解决 —— 生产状态更改统一经
     * {@link SourceArbitrationCommandService}（锁序 + 归属校验 + 取消优先）。
     * 无 Asset 写入路径的轻量委托（PLUGIN-03B.2 七：不再自持状态变更逻辑）。
     */
    @Transactional
    public void markResolved(UUID taskId, String sourceId) {
        assertKnownSource(sourceId);
        commandService.applySourceSelection(
                new com.unifiedmedia.cms.service.SourceArbitrationCommandService.ApplyCommand(
                        taskId, null, sourceId, null, null));
    }

    /** 该 Task 当前唯一的 PENDING 来源（无或多个 → 拒绝，fail closed）。 */
    @Transactional(readOnly = true)
    public String currentPendingSource(UUID taskId) {
        List<PipelineSourceArbitration> pending =
                repository.findByTaskIdAndStatus(taskId, PipelineSourceArbitration.STATUS_PENDING);
        if (pending.size() != 1) {
            throw new IllegalStateException("当前待裁决来源不唯一或不存在（" + pending.size() + " 行）");
        }
        return pending.get(0).getSourceId();
    }

    /** skip 当前来源（委托原子命令）。 */
    @Transactional
    public void skipCurrent(UUID taskId, String sourceId) {
        commandService.skipCurrentSource(taskId, sourceId);
    }

    /** skip-all（委托原子命令；仅合法待裁决 Task）。 */
    @Transactional
    public void skipAll(UUID taskId) {
        commandService.skipAllSources(taskId);
    }

    /** provider 恢复判断：该来源已解决/已跳过 → 不再执行（SKIPPED 语义由 provider 返回）。 */
    @Transactional(readOnly = true)
    public boolean isResolvedOrSkipped(UUID taskId, String sourceId) {
        return repository.findByTaskIdAndSourceId(taskId, sourceId)
                .map(r -> PipelineSourceArbitration.STATUS_RESOLVED.equals(r.getStatus())
                        || PipelineSourceArbitration.STATUS_SKIPPED.equals(r.getStatus()))
                .orElse(false);
    }

    @Transactional(readOnly = true)
    public List<String> resolvedSourceIds(UUID taskId) {
        return repository.findByTaskIdAndStatus(taskId, PipelineSourceArbitration.STATUS_RESOLVED)
                .stream().map(PipelineSourceArbitration::getSourceId).toList();
    }

    @Transactional(readOnly = true)
    public List<PipelineSourceArbitration> findByTaskIdAndStatus(UUID taskId, String status) {
        return repository.findByTaskIdAndStatus(taskId, status);
    }

    @Transactional(readOnly = true)
    public boolean isSkipAll(UUID taskId) {
        return taskRepository.findById(taskId)
                .map(t -> MODE_SKIP_ALL.equals(t.getSourceArbitrationMode()))
                .orElse(false);
    }

    /** 取消中的 Run 拒绝 apply/skip/resume（fail closed）；同时校验来源行状态未损坏。 */
    @Transactional(readOnly = true)
    public void assertRunNotCancelling(UUID runId) {
        if (runId == null) return;
        var run = runRepository.findById(runId)
                .orElseThrow(() -> new IllegalArgumentException("Run not found: " + runId));
        if (run.getStatus() == com.unifiedmedia.cms.entity.PipelineRunStatus.CANCELLING
                || run.getStatus() == com.unifiedmedia.cms.entity.PipelineRunStatus.CANCELLED) {
            throw new IllegalStateException("Run 正在取消/已取消，拒绝该操作");
        }
        for (PipelineSourceArbitration row : repository.findByRunIdOrderByCreatedAtAsc(runId)) {
            String st = row.getStatus();
            if (!PipelineSourceArbitration.STATUS_PENDING.equals(st)
                    && !PipelineSourceArbitration.STATUS_RESOLVED.equals(st)
                    && !PipelineSourceArbitration.STATUS_SKIPPED.equals(st)) {
                throw new IllegalStateException("来源裁决状态损坏（非法状态值），拒绝继续");
            }
        }
    }
}
