package com.unifiedmedia.cms.product;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.unifiedmedia.cms.entity.PipelineRun;
import com.unifiedmedia.cms.pipeline.core.VfsFile;
import com.unifiedmedia.cms.pipeline.engine.JobSourceScanner;
import com.unifiedmedia.cms.pipeline.run.PipelineCancellationException;
import com.unifiedmedia.cms.pipeline.run.PipelineCancellationGuard;
import com.unifiedmedia.cms.pipeline.run.PipelineRunService;
import com.unifiedmedia.cms.pipeline.run.RunExecutionStrategy;
import com.unifiedmedia.cms.pipeline.schedule.ScheduledWorkAbortedException;
import com.unifiedmedia.cms.pipeline.storage.StoragePaths;
import com.unifiedmedia.cms.repository.PipelineRunRepository;
import com.unifiedmedia.cms.repository.PipelineTaskRepository;
import com.unifiedmedia.cms.repository.StorageNodeRepository;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;

import java.time.LocalDateTime;
import java.util.*;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * 图书整理（Novel Organizer）运行期执行策略：
 * 负责解析冻结的 {@code bookPlan}、固化目录扫描清单，并按冻结执行模式（串行或有界滑动窗口并行）
 * 逐件提交给 {@link BookTaskExecution}。
 */
@Component
@Order(20)
public class BookOrganizerRunExecutionStrategy implements RunExecutionStrategy {

    private final BookTaskExecution bookTasks;
    private final StorageNodeRepository storageNodeRepository;
    private final JobSourceScanner sourceScanner;
    private final PipelineTaskRepository taskRepository;
    private final PipelineRunRepository runRepository;
    private final PipelineRunService runService;
    private final PipelineCancellationGuard cancellationGuard;
    private final int batchWindow;

    @Autowired
    public BookOrganizerRunExecutionStrategy(
            BookTaskExecution bookTasks,
            StorageNodeRepository storageNodeRepository,
            JobSourceScanner sourceScanner,
            PipelineTaskRepository taskRepository,
            PipelineRunRepository runRepository,
            PipelineRunService runService,
            PipelineCancellationGuard cancellationGuard,
            @Value("${cms.schedule.batch-window:6}") int batchWindow) {
        this.bookTasks = bookTasks;
        this.storageNodeRepository = storageNodeRepository;
        this.sourceScanner = sourceScanner;
        this.taskRepository = taskRepository;
        this.runRepository = runRepository;
        this.runService = runService;
        this.cancellationGuard = cancellationGuard;
        this.batchWindow = batchWindow;
    }

    @Override
    public boolean supports(PipelineRun run) {
        return run != null && run.getBookPlan() != null;
    }

    @Override
    public void execute(PipelineRun run, UUID onlyTaskId) {
        var json = new ObjectMapper();
        var plan = json.convertValue(run.getBookPlan(), BookRunConfiguration.Plan.class);
        var node = storageNodeRepository.findById(run.getInputStorageNodeIdSnapshot())
                .orElseThrow(() -> new IllegalStateException("来源存储不存在"));
        if (Boolean.TRUE.equals(node.getIsMaintaining())) throw new IllegalStateException("来源存储正在维护");
        cancellationGuard.throwIfCancellationRequested(run.getId());
        var configs = run.getJobConfigsSnapshot() == null ? Map.<String, Object>of() : run.getJobConfigsSnapshot();
        var formats = plan.content().stream().map(item -> item.information().plugins().format()).collect(Collectors.toSet());
        var selected = configs.get(SelectedOrganizerInputs.KEY);
        List<VfsFile> files;
        if (onlyTaskId != null) {
            try {
                var task = taskRepository.findById(onlyTaskId).orElseThrow(() -> new IllegalStateException("待恢复文件不存在"));
                if (!run.getId().equals(task.getRunId()) || !run.getJobId().equals(task.getJobId()))
                    throw new IllegalStateException("待恢复文件归属已变化");
                String path = task.getFilePath();
                var candidates = selected == null ? sourceScanner.scanFiles(node, path)
                        : SelectedOrganizerInputs.restore(node, selected);
                String canonical = StoragePaths.resource(node, path);
                files = candidates.stream().filter(file -> !file.isDirectory() && canonical.equals(
                        StoragePaths.resource(node, file.getRemotePath()))).toList();
                if (files.size() != 1) throw new IllegalStateException("待恢复文件不在本次选择中或已不可读取");
            } catch (RuntimeException failure) {
                // 目标任务在自身生命周期 begin 之前即失败：落 FAILED + 安全原因后照常抛出，
                // 由最外层边界终结 Run；任务已删除（恢复竞态）时服务内部静默跳过。
                runService.failAttemptedTask(run.getId(), onlyTaskId, failure.getMessage());
                throw failure;
            }
        } else {
            files = selected == null ? sourceScanner.scanFiles(node, run.getInputPathSnapshot()).stream()
                    .filter(file -> !file.isDirectory() && formats.contains(file.getFormat())).toList()
                    : SelectedOrganizerInputs.restore(node, selected);
        }
        if (files.isEmpty()) throw new IllegalStateException("来源目录没有本次支持的图书文件");
        if (files.stream().anyMatch(file -> !formats.contains(file.getFormat())))
            throw new IllegalStateException("所选格式不属于冻结的整理方案");

        if (selected == null && onlyTaskId == null && !configs.containsKey(SelectedOrganizerInputs.PLANNED_KEY)) {
            var planned = new LinkedHashMap<>(run.getJobConfigsSnapshot() == null
                    ? Map.<String, Object>of() : run.getJobConfigsSnapshot());
            planned.put(SelectedOrganizerInputs.PLANNED_KEY, SelectedOrganizerInputs.freeze(files));
            // 字段级更新只写快照列与 updated_at：取消意图与取消时间不可能被本写抹除。
            runRepository.updateJobConfigsSnapshotById(run.getId(), planned, LocalDateTime.now());
        }
        UUID worker = Objects.requireNonNull(run.getExecutionOwner(), "运行尚未领取执行权");
        Function<VfsFile, CompletableFuture<BookTaskExecution.Result>> dispatch =
                file -> settleBookFileOutcome(executeBookFileOutcome(run, worker, plan, file), run, file);
        if ("serial".equals(resolveExecutionMode(run))) {
            for (var file : files) {
                cancellationGuard.throwIfCancellationRequested(run.getId());
                awaitBookFile(dispatch.apply(file));
            }
            return;
        }
        var window = Math.max(1, batchWindow);
        var queue = new ArrayDeque<>(files);
        var inflight = new ArrayList<CompletableFuture<BookTaskExecution.Result>>();
        try {
            RuntimeException beginFailure = null;
            while (!queue.isEmpty()) {
                while (!queue.isEmpty() && inflight.size() < window) {
                    cancellationGuard.throwIfCancellationRequested(run.getId());
                    inflight.add(dispatch.apply(queue.poll()));
                }
                if (queue.isEmpty()) break;
                try {
                    CompletableFuture.anyOf(inflight.toArray(new CompletableFuture<?>[0])).join();
                } catch (RuntimeException failure) {
                    var cancelled = PipelineCancellationException.unwrap(failure);
                    if (cancelled != null) throw cancelled;
                    if (causeOf(failure) instanceof ScheduledWorkAbortedException) {
                        // 排队件按组取消：业务链已收敛 CANCELLED
                    } else if (beginFailure == null) beginFailure = failure;
                }
                var completed = inflight.iterator();
                while (completed.hasNext()) {
                    var outcome = completed.next();
                    if (!outcome.isDone()) continue;
                    try {
                        outcome.join();
                    } catch (RuntimeException failure) {
                        var cancelled = PipelineCancellationException.unwrap(failure);
                        if (cancelled != null) {
                            completed.remove();
                            throw cancelled;
                        }
                        if (causeOf(failure) instanceof ScheduledWorkAbortedException) {
                            // 排队件按组取消
                        } else if (beginFailure == null) beginFailure = failure;
                    }
                    completed.remove();
                }
            }
            if (beginFailure != null) throw beginFailure;
        } finally {
            awaitBookFiles(inflight);
        }
    }

    private CompletableFuture<BookTaskExecution.Result> executeBookFileOutcome(
            PipelineRun run, UUID worker, BookRunConfiguration.Plan plan, VfsFile file) {
        try {
            return bookTasks.executeAsync(run.getId(), worker, plan, file);
        } catch (RuntimeException syncFailure) {
            return CompletableFuture.failedFuture(syncFailure);
        }
    }

    private CompletableFuture<BookTaskExecution.Result> settleBookFileOutcome(
            CompletableFuture<BookTaskExecution.Result> outcome, PipelineRun run, VfsFile file) {
        return outcome.whenComplete((result, failure) -> {
            if (failure == null) return;
            var cause = failure instanceof CompletionException && failure.getCause() != null ? failure.getCause() : failure;
            if (cause instanceof PipelineCancellationException) return;
            var existing = taskRepository.findByRunIdAndFilePath(run.getId(), file.getRemotePath());
            if (existing.isPresent())
                runService.failAttemptedTask(run.getId(), existing.get().getId(), cause.getMessage());
            else runService.failUnstartedTask(run.getId(), file.getRemotePath(), cause.getMessage());
        });
    }

    private static void awaitBookFile(CompletableFuture<?> outcome) {
        try {
            outcome.join();
        } catch (RuntimeException failure) {
            var cancelled = PipelineCancellationException.unwrap(failure);
            if (cancelled != null) throw cancelled;
            if (causeOf(failure) instanceof ScheduledWorkAbortedException) return;
            throw failure;
        }
    }

    private static void awaitBookFiles(List<? extends CompletableFuture<?>> pending) {
        try {
            CompletableFuture.allOf(pending.toArray(new CompletableFuture<?>[0])).join();
        } catch (RuntimeException failure) {
            var cancelled = PipelineCancellationException.unwrap(failure);
            if (cancelled != null) throw cancelled;
            if (causeOf(failure) instanceof ScheduledWorkAbortedException) return;
            throw failure;
        }
    }

    private static Throwable causeOf(Throwable failure) {
        return failure instanceof CompletionException && failure.getCause() != null ? failure.getCause() : failure;
    }

    private static String resolveExecutionMode(PipelineRun run) {
        Map<String, Object> jobConfigs = run.getJobConfigsSnapshot();
        if (jobConfigs != null) {
            Object mode = jobConfigs.get("executionMode");
            if (mode instanceof String s && ("serial".equals(s) || "parallel".equals(s))) {
                return s;
            }
        }
        return "serial";
    }
}
