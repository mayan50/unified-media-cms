package com.unifiedmedia.cms.library.service;

import com.unifiedmedia.cms.entity.LibraryScanItem;
import com.unifiedmedia.cms.entity.LibraryScanJob;
import com.unifiedmedia.cms.entity.PipelineRun;
import com.unifiedmedia.cms.entity.PipelineTask;
import com.unifiedmedia.cms.library.model.LibraryEnums;
import com.unifiedmedia.cms.pipeline.run.PipelineCancellationException;
import com.unifiedmedia.cms.pipeline.run.PipelineCancellationGuard;
import com.unifiedmedia.cms.pipeline.run.RunExecutionStrategy;
import com.unifiedmedia.cms.repository.LibraryScanItemRepository;
import com.unifiedmedia.cms.repository.LibraryScanJobRepository;
import com.unifiedmedia.cms.repository.PipelineTaskRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.LocalDateTime;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * LIBRARY-01 作业整合：库扫描/整理在原任务 Run 中的执行分支。
 *
 * <p>PipelineJobService.executeRunInternal 检测到 Run 快照携带 libraryScanRequest 时委托本组件。
 * 职责分工（单一执行归属，不并行扩展独立调度）：
 * <ul>
 *   <li>原任务体系承载：PipelineTask 逐分项记账、Run/Task 状态与取消由原取消服务收敛，
 *       处理记录／任务记录直接可追踪；</li>
 *   <li>库服务内部复用：发现/计划复用 {@link LibraryScanExecutor#discover}（可重入检查点），
 *       逐项独立事务复用 {@link LibraryScanItemProcessor}，组清单写回复用
 *       {@link LibraryScanExecutor#syncTouchedGroups}，汇总复用 {@link LibraryScanExecutor#finalizeJob}；
 *       library_scan_jobs/items 只作为逐项检查点存储（pipelineJobId 非空）；</li>
 *   <li>取消：PipelineCancellationGuard（DB Run 权威）在分项边界协作式退出；
 *       退出时把库侧未执行分项与作业收敛为 CANCELLED，原任务侧由取消服务统一收敛。</li>
 * </ul>
 */
@Slf4j
@Component
@Order(30)
@RequiredArgsConstructor
public class LibraryScanRunExecution implements RunExecutionStrategy {

    @Override
    public boolean supports(PipelineRun run) {
        return run != null && run.getLibraryScanRequestSnapshot() != null;
    }

    private final LibraryMaintenanceExecution maintenance;
    private final LibraryScanJobRepository scanJobs;
    private final LibraryScanItemRepository items;
    private final LibraryScanExecutor executor;
    private final LibraryScanItemProcessor processor;
    private final PipelineTaskRepository tasks;
    private final PipelineCancellationGuard cancellationGuard;
    private final TransactionTemplate transactionTemplate;
    private final com.unifiedmedia.cms.product.BookTaskEvents events;

    /** 分项状态 → 原任务 Task 状态（口径与 Run 聚合规则一致）。 */
    private static String taskStatusOf(String itemState) {
        return switch (itemState) {
            case LibraryEnums.ScanItemState.PROCESSED -> "SUCCESS";
            case LibraryEnums.ScanItemState.SKIPPED_UNCHANGED -> "SKIPPED";
            case LibraryEnums.ScanItemState.FAILED -> "FAILED";
            case LibraryEnums.ScanItemState.CANCELLED -> "CANCELLED";
            default -> "PENDING";
        };
    }

    public void execute(PipelineRun run, UUID onlyTaskId) {
        if (run.getLibraryScanRequestSnapshot().containsKey("operation")) {
            maintenance.execute(run, onlyTaskId);
            return;
        }
        LibraryScanRequest request = LibraryScanRequest.fromMap(run.getLibraryScanRequestSnapshot());
        UUID internalJobId = request.internalJobId();
        if (internalJobId == null) throw new IllegalStateException("库扫描作业缺少检查点作业标识");
        LibraryScanJob job = scanJobs.findById(internalJobId)
                .orElseThrow(() -> new IllegalStateException("库扫描检查点作业不存在: " + internalJobId));
        if (!run.getJobId().equals(job.getPipelineJobId())) {
            throw new IllegalStateException("库扫描检查点作业不属于当前处理记录");
        }
        try {
            String onlyRelativePath;
            if (onlyTaskId == null) {
                // 整次继续恢复失败及未执行项，成功项不重放。
                resetUnfinishedItems(internalJobId);
                onlyRelativePath = null;
            } else {
                onlyRelativePath = resetItemForTaskRetry(run, job, onlyTaskId);
            }
            transactionTemplate.executeWithoutResult(s -> executor.discover(internalJobId, onlyRelativePath));
            markJobRunning(job.getId(), run.getId());
            syncTasksFromItems(run, job, onlyRelativePath);
            processLoop(run, job, onlyRelativePath);
            executor.syncTouchedGroups(job.getId(), new HashSet<>());
            executor.finalizeJob(job.getId());
            syncTasksFromItems(run, job, onlyRelativePath);
            log.info("[LibraryScanRun] Run {} 库扫描完成 internalJob={}", run.getId(), job.getId());
        } catch (PipelineCancellationException cancelled) {
            executor.syncTouchedGroups(job.getId(), Set.of());
            executor.convergeCancellation(job.getId());
            throw cancelled;
        } catch (Exception failure) {
            executor.syncTouchedGroups(job.getId(), Set.of());
            executor.convergeFailure(job.getId(), failure);
            throw failure;
        }
    }

    /** 任务级重试：只复位该任务对应的检查点分项（FAILED→PENDING），其余分项不动。 */
    private String resetItemForTaskRetry(PipelineRun run, LibraryScanJob job, UUID onlyTaskId) {
        PipelineTask task = tasks.findById(onlyTaskId)
                .orElseThrow(() -> new IllegalStateException("待重试任务不存在"));
        if (!run.getId().equals(task.getRunId()) || !run.getJobId().equals(task.getJobId())) {
            throw new IllegalStateException("待重试任务归属已变化");
        }
        String relative = LibraryScanExecutor.relativePath(job.getSourceRoot(), task.getFilePath());
        LibraryScanItem item = items.findByJobIdAndRelativePath(job.getId(), relative)
                .orElseThrow(() -> new IllegalStateException("任务对应的扫描分项不存在，请重新发起扫描"));
        transactionTemplate.executeWithoutResult(s -> {
            item.setState(LibraryEnums.ScanItemState.PENDING);
            item.setError(null);
            items.save(item);
        });
        return relative;
    }

    private void resetUnfinishedItems(UUID jobId) {
        transactionTemplate.executeWithoutResult(s -> {
            for (LibraryScanItem item : items.findByJobIdAndStateInOrderByRelativePathAsc(jobId,
                    List.of(LibraryEnums.ScanItemState.CANCELLED, LibraryEnums.ScanItemState.FAILED))) {
                item.setState(LibraryEnums.ScanItemState.PENDING);
                item.setError(null);
                items.save(item);
            }
        });
    }

    private void markJobRunning(UUID jobId, UUID runId) {
        transactionTemplate.executeWithoutResult(s -> scanJobs.findById(jobId).ifPresent(job -> {
            if (!LibraryEnums.ScanStatus.RUNNING.equals(job.getStatus())) job.setStatus(LibraryEnums.ScanStatus.RUNNING);
            job.setPipelineRunId(runId);
            scanJobs.save(job);
        }));
    }

    /** 发现后把全部分项镜像到原任务 Task（补建缺失行；已终态分项如实映射，不重复执行）。 */
    private void syncTasksFromItems(PipelineRun run, LibraryScanJob job, String onlyRelativePath) {
        transactionTemplate.executeWithoutResult(s -> {
            for (LibraryScanItem item : items.findByJobIdOrderByRelativePathAsc(job.getId())) {
                if (onlyRelativePath != null && !onlyRelativePath.equals(item.getRelativePath())) continue;
                String absolute = absolutePath(job, item);
                boolean existedInThisRun = tasks.findByRunIdAndFilePath(run.getId(), absolute).isPresent();
                PipelineTask task = ensureTask(run, job, item);
                String target = taskStatusOf(item.getState());
                // 本次运行没有处理过的已登记分项（此前运行完成）如实记为 SKIPPED，不冒充本次成果。
                if ("SUCCESS".equals(target) && !existedInThisRun) target = "SKIPPED";
                if (isTerminalTask(task.getStatus()) && !"PENDING".equals(target)) continue;
                applyTaskState(task, item, target, run);
                tasks.save(task);
                events.changed(task);
            }
        });
    }

    private void processLoop(PipelineRun run, LibraryScanJob job, String onlyRelativePath) {
        while (true) {
            // 分项边界检查点：Run 取消以数据库权威状态为准，协作式退出（与逐项处理同口径）。
            cancellationGuard.throwIfCancellationRequested(run.getId());
            LibraryScanItem next = transactionTemplate.execute(status ->
                    items.findByJobIdAndStateInOrderByRelativePathAsc(job.getId(),
                            List.of(LibraryEnums.ScanItemState.PENDING)).stream()
                            .filter(item -> onlyRelativePath == null || onlyRelativePath.equals(item.getRelativePath()))
                            .findFirst().orElse(null));
            if (next == null) return;
            PipelineTask task = transactionTemplate.execute(status -> {
                PipelineTask t = ensureTask(run, job, next);
                if (isTerminalTask(t.getStatus())) return null;
                t.setStatus("RUNNING");
                t.setErrorMessage(null);
                Map<String, Object> outcome = t.getOrganizationOutcome() == null
                        ? new LinkedHashMap<>() : new LinkedHashMap<>(t.getOrganizationOutcome());
                outcome.put("version", 1);
                outcome.put("current", "LIBRARY_SCAN");
                outcome.put("startedAt", LocalDateTime.now().toString());
                t.setOrganizationOutcome(outcome);
                tasks.saveAndFlush(t);
                return t;
            });
            if (task == null) {
                // 原任务侧该分项已是终态（如取消收敛）：库侧分项同步收敛，不再重复执行。
                transactionTemplate.executeWithoutResult(s -> {
                    LibraryScanItem stale = items.findById(next.getId()).orElse(null);
                    if (stale == null) return;
                    stale.setState(LibraryEnums.ScanItemState.CANCELLED);
                    stale.setError("对应任务已结束，分项未执行");
                    items.save(stale);
                });
                continue;
            }
            events.changed(task);
            LibraryScanItemProcessor.ItemResult result = processor.process(job.getId(), next.getId());
            UUID taskId = task.getId();
            transactionTemplate.executeWithoutResult(s -> {
                LibraryScanItem fresh = items.findById(next.getId()).orElse(null);
                PipelineTask t = tasks.findById(taskId).orElse(null);
                if (fresh == null || t == null) return;
                applyTaskState(t, fresh, taskStatusOf(fresh.getState()), run);
                tasks.save(t);
            });
            events.changed(tasks.findById(task.getId()).orElseThrow());

        }
    }

    private boolean isTerminalTask(String status) {
        return List.of("SUCCESS", "WARN", "SKIPPED", "FAILED", "CANCELLED", "PENDING_ARBITRATION").contains(status);
    }

    private PipelineTask ensureTask(PipelineRun run, LibraryScanJob job, LibraryScanItem item) {
        String absolute = absolutePath(job, item);
        PipelineTask task = tasks.findByRunIdAndFilePath(run.getId(), absolute).orElse(null);
        if (task != null) return task;
        return tasks.saveAndFlush(PipelineTask.builder()
                .runId(run.getId()).jobId(run.getJobId()).filePath(absolute).build());
    }

    private void applyTaskState(PipelineTask task, LibraryScanItem item, String status, PipelineRun run) {
        task.setStatus(status);
        task.setErrorMessage(item.getError());
        Map<String, Object> outcome = task.getOrganizationOutcome() == null
                ? new LinkedHashMap<>() : new LinkedHashMap<>(task.getOrganizationOutcome());
        outcome.put("version", 1);
        outcome.put("current", "LIBRARY_SCAN");
        Map<String, Object> summary = new HashMap<>();
        if (item.getOutcome() != null) {
            for (String key : List.of("groupDisplayName", "entryDisplayName", "remotePath", "sourceCleanup",
                    "stage", "reason", "unchanged-location-already-registered")) {
                Object v = item.getOutcome().get(key);
                if (v != null) summary.put(key, v);
            }
        }
        if (item.getState().equals(LibraryEnums.ScanItemState.SKIPPED_UNCHANGED)
                && !summary.containsKey("reason")) {
            summary.put("reason", "unchanged-location-already-registered");
        }
        outcome.put("scanItem", summary);
        task.setOrganizationOutcome(outcome);
    }

    private static String absolutePath(LibraryScanJob job, LibraryScanItem item) {
        String root = job.getSourceRoot() == null ? "" : job.getSourceRoot();
        String normalizedRoot = root.endsWith("/") ? root : root + "/";
        return normalizedRoot + item.getRelativePath();
    }
}
