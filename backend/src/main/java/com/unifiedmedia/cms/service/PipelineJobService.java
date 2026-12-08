package com.unifiedmedia.cms.service;

import com.unifiedmedia.cms.dto.PipelineJobResponse;
import com.unifiedmedia.cms.entity.*;
import com.unifiedmedia.cms.pipeline.core.*;
import com.unifiedmedia.cms.pipeline.engine.JobSourceScanner;
import com.unifiedmedia.cms.pipeline.payload.PipelineKeys;
import com.unifiedmedia.cms.pipeline.run.PipelineCancellationException;
import com.unifiedmedia.cms.pipeline.run.PipelineCancellationGuard;
import com.unifiedmedia.cms.pipeline.run.PipelineRunCancellationService;
import com.unifiedmedia.cms.pipeline.run.PipelineRunService;
import com.unifiedmedia.cms.pipeline.spi.PipelineEventListener;
import com.unifiedmedia.cms.repository.*;
import com.unifiedmedia.cms.security.SensitiveConfigSanitizer;
import jakarta.persistence.criteria.Predicate;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.scheduling.annotation.Async;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.*;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executor;

@Slf4j
@Service
@RequiredArgsConstructor
public class PipelineJobService implements com.unifiedmedia.cms.pipeline.run.PipelineRunExecutor.PipelineJobServiceGateway, ResumedTaskExecutor {

    private static final int BOOK_FILE_CONCURRENCY=2;
    // FIX-01 二段：旧固定波次并发（2 件整波等待）退役，保留常量仅供历史记录对照。

    private final PipelineJobRepository jobRepository;
    private final PipelineTaskRepository taskRepository;
    private final PipelineRunRepository runRepository;
    private final PipelineRunService runService;
    private final PipelineTaskNodeLogRepository taskNodeLogRepository;
    private final List<PipelineEventListener> eventListeners;

    private final Executor pipelineTaskExecutor;
    /** 批次派发窗口（FIX-01 复核二轮）：并行批次同时在飞的文件数上限，
     *  逐件收口即补位——一次目录扫描不再把整批压入执行队列（REQ-BATCH-01）。 */
    @org.springframework.beans.factory.annotation.Value("${cms.schedule.batch-window:6}")
    private int batchWindow;
    private final JobSourceScanner sourceScanner;
    private final StorageNodeRepository storageNodeRepository;
    /** DEV-06C.1：取消检查器（数据库权威状态）与统一取消收敛入口 */
    private final PipelineCancellationGuard cancellationGuard;
    private final PipelineRunCancellationService cancellationService;
    private final SensitiveConfigSanitizer sensitiveSanitizer;
    private final com.unifiedmedia.cms.content.TaskImageStagingService taskImages;
    private final com.unifiedmedia.cms.plugin.PluginRuntimeGate pluginRuntime;
    /** LIBRARY-01 作业整合：库扫描提交校验/落账与原任务 Run 内执行分支 */
    private final com.unifiedmedia.cms.library.service.LibraryScanService libraryScanService;
    private final com.unifiedmedia.cms.library.service.LibraryScanRunExecution libraryScanExecution;
    /**
     * 运行期执行策略列表（Spring 容器按 {@code @Order} 自动收集所有业务域实现）。
     * 非 Spring 单测直接构造本类时为 null，退回下方本地兜底集合以保持兼容。
     */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private List<com.unifiedmedia.cms.pipeline.run.RunExecutionStrategy> executionStrategies;
    /** 兼容非 Spring 单测通过反射注入 bookTasks/bookOperations 的场景。 */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.unifiedmedia.cms.product.BookTaskExecution bookTasks;
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.unifiedmedia.cms.product.BookOperationExecution bookOperations;
    /**
     * 执行权释放事件发布器：通过同步事件通知 {@link RunResumeHandover} 接手同 Run 待续跑任务，
     * 不再反向持有 {@link RunResumeHandover} 引用（消除双向循环依赖）。
     */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private org.springframework.context.ApplicationEventPublisher eventPublisher;


    // ==================== 提交作业 ====================

    @Transactional
    public PipelineJobResponse submitBookOperation(String name,UUID storage,String path,Map<String,Object> configs,
            com.unifiedmedia.cms.product.BookOperationPlan operation) {
        Objects.requireNonNull(operation);Objects.requireNonNull(storage);
        if(name==null||name.isBlank()||path==null||path.isBlank())throw new IllegalArgumentException("名称或输入位置不能为空");
        if(jobRepository.existsByName(name.trim()))throw new IllegalArgumentException("名称已存在");
        var map=new com.fasterxml.jackson.databind.ObjectMapper().convertValue(operation,
                new com.fasterxml.jackson.core.type.TypeReference<Map<String,Object>>(){});
        return toResponse(jobRepository.save(PipelineJob.builder().name(name.trim()).status("PENDING").triggerMode("MANUAL")
                .inputStorageNodeId(storage).inputPathText(path).sourceFileAction("NONE")
                .jobConfigs(new LinkedHashMap<>(configs)).bookOperation(map).build()));
    }

    @Transactional
    public PipelineJobResponse submitBookJob(String name,UUID storage,String path,Map<String,Object> configs,
            com.unifiedmedia.cms.product.BookRunConfiguration.Request request) {
        Objects.requireNonNull(request);Objects.requireNonNull(storage);
        if(name==null||name.isBlank()||path==null||path.isBlank())throw new IllegalArgumentException("整理名称或输入位置不能为空");
        if(jobRepository.existsByName(name.trim()))throw new IllegalArgumentException("名称已存在: "+name.trim());
        var json=new com.fasterxml.jackson.databind.ObjectMapper();
        var job=PipelineJob.builder().name(name.trim()).status("PENDING").triggerMode("MANUAL")
                .inputStorageNodeId(storage).inputPathText(path).sourceFileAction("NONE")
                .jobConfigs(new LinkedHashMap<>(configs)).bookRequest(json.convertValue(request,
                        new com.fasterxml.jackson.core.type.TypeReference<Map<String,Object>>(){})).build();
        return toResponse(jobRepository.save(job));
    }

    /**
     * LIBRARY-01 作业整合：库扫描/整理提交——校验与检查点落账复用 LibraryScanService
     * （同一套 S4 来源/目标校验），执行承载改为原任务 PipelineJob/Run/Task：
     * 处理记录/任务记录直接可追踪，取消与重试走原任务机制；独立库作业调度停止。
     */
    @Transactional
    public PipelineJobResponse submitLibraryScanJob(String name,
            com.unifiedmedia.cms.library.service.LibraryScanRequest request) {
        Objects.requireNonNull(request);Objects.requireNonNull(request.libraryId());
        // LIBRARY-01：未显式命名时按默认前缀生成唯一名称（处理记录按名称可辨识，不要求前端必须传名）。
        String effectiveName=name==null||name.isBlank()
                ?"库整理-"+java.time.format.DateTimeFormatter.ofPattern("yyyyMMddHHmmssSSS")
                        .format(java.time.LocalDateTime.now())
                :name.trim();
        if(jobRepository.existsByName(effectiveName))throw new IllegalArgumentException("名称已存在: "+effectiveName);
        var job=jobRepository.saveAndFlush(PipelineJob.builder().name(effectiveName).status("PENDING")
                .triggerMode("MANUAL").sourceFileAction("NONE").jobConfigs(new LinkedHashMap<String,Object>()).build());
        var internal=libraryScanService.createInternalJob(request,job.getId());
        job.setInputStorageNodeId(internal.getSourceNodeId());
        job.setInputPathText(internal.getSourceRoot());
        var payload=new LinkedHashMap<>(request.toMap());
        payload.put("internalJobId",internal.getId().toString());
        job.setLibraryScanRequest(payload);
        return toResponse(jobRepository.saveAndFlush(job));
    }


    // ==================== 作业操作（Run 语义，DEV-03） ====================

    /**
     * 启动 Job：同步事务内创建新 Run（含配置快照与并发防护）。
     * <p>
     * ⚠️ 不再删除旧 Task/节点日志 — 每次启动创建新 Run，历史全部保留。
     * 调用方必须在事务提交后（本方法返回即为提交）再调度
     * {@code runExecutor.executeRun(run.getId())} 异步执行。
     *
     * @throws PipelineRunService.ActiveRunExistsException 已有活跃 Run（Controller 转 409）
     */
    @Transactional
    public PipelineRun startRun(UUID jobId, RunTriggerType triggerType) {
        return runService.createRun(jobId, triggerType);
    }

    /** 便捷重载：默认 MANUAL 触发 */
    @Transactional
    public PipelineRun startRun(UUID jobId) {
        return runService.createRun(jobId, RunTriggerType.MANUAL);
    }

    /**
     * 继续 Job 的最新 Run（DEV-03.1）：
     * <p>
     * 1. 原子激活：Job 行锁 + 活跃检查（与 manual start / scheduler 同一并发保护），
     *    清空过时的 finishedAt/errorMessage/statusMessage，Run 切回 RUNNING；
     * 2. 使用原 Run 的配置快照重新扫描，只处理失败/未完成/尚未创建的文件，
     *    已成功（SUCCESS/WARN/PENDING_ARBITRATION/SKIPPED）的 Task 不重新执行；
     * 3. 历史全部保留，不创建隐式新 Run。
     *
     * @return 被激活的 Run（事务已提交，调用方可安全调度异步执行）
     */
    @Transactional
    public PipelineRun continueLatestRun(UUID jobId) {
        PipelineRun latest = runService.getLatestRun(jobId)
                .orElseThrow(() -> new IllegalStateException("Job 没有任何 Run，无法继续"));
        return runService.activateRun(jobId, latest.getId());
    }

    /**
     * 重试单个 Task — 仍属于原 Run（不创建隐式新 Run），使用原 Run 的
     * 配置快照与执行图，不允许从最新 Job 配置"偷取"数据。
     * <p>
     */
    /**
     * 重试单个 Task — 仍属于原 Run（不创建隐式新 Run），使用原 Run 的
     * 配置快照与执行图，不允许从最新 Job 配置"偷取"数据。
     * <p>
     * ★ DEV-03.2：完整 try/catch/finally 生命周期 — 调用前 Run 已由
     * {@link #activateRunForRetry} 原子激活为 RUNNING；本方法任何阶段
     * （查询/路径校验/VfsFile 构建/图解析/配置提取/执行）失败都会把
     * Task 与 Run 正确置为 FAILED（含 finishedAt/errorMessage/WS 事件），
     * 所有 return 分支经 finally 统一聚合，绝不留下 RUNNING 僵尸 Run。
     * <p>
     * <p>
     * ★ DEV-05：retry 不再删除旧节点日志 —— 旧 Attempt 只读保留，本次执行分配新的
     * taskAttemptNo（通过 Task 行锁事务内分配），所有 Attempt 以 APPEND 方式追加。
     */
    @Async
    public void retryTask(UUID taskId, UUID expectedRunId) {
        if(expectedRunId==null)throw new IllegalStateException("缺少固定流程运行记录");
        executeBookTask(taskId,expectedRunId);
    }
    @Transactional
    public PipelineRun activateRunForRetry(UUID taskId) {
        // Job 行锁先行（runService.activateRun 内部 lockJobForUpdate），
        // 之后再取 Task 行锁 —— 与 Node retry / resume 保持 Job → Task 顺序
        PipelineTask ref = taskRepository.findById(taskId)
                .orElseThrow(() -> new IllegalArgumentException("Task not found: " + taskId));
        if (ref.getRunId() == null) return null; // LEGACY 数据，无 Run 可激活
        PipelineRun run = runService.activateRun(ref.getJobId(), ref.getRunId());
        PipelineTask locked = taskRepository.lockById(taskId)
                .orElseThrow(() -> new IllegalArgumentException("Task not found: " + taskId));
        if (!run.getId().equals(locked.getRunId()) || !run.getJobId().equals(locked.getJobId())) {
            throw new IllegalStateException("Task 的 Job/Run 归属在 retry 激活期间发生变化");
        }
        if (PipelineTaskStatus.RUNNING.name().equals(locked.getStatus())) {
            throw new IllegalStateException("Task 正在执行中，不能重试");
        }
        if(run.getBookPlan()!=null||run.getBookOperation()!=null||run.getLibraryScanRequestSnapshot()!=null) {
            if(!Set.of("FAILED","PENDING").contains(locked.getStatus()))
                throw new IllegalStateException("只有失败或尚未执行的任务可以重试；已完成任务请重新整理");
            ResumeCredential.consume(locked);
            locked.setStatus("PENDING");locked.setErrorMessage(null);taskRepository.save(locked);
            return run;
        }
        throw new IllegalStateException("旧节点编排已退役，此记录仅供查看");
    }

    /**
     * 同批有其他任务在跑时，为本 Run 内的 FAILED 任务签发排队重试凭据，
     * 待当前持权任务结束释放执行权时由 {@link RunResumeHandover#drain} 自动接手一次。
     */
    @Transactional
    public boolean queueFailedRetryIfRunActive(UUID taskId) {
        PipelineTask ref = taskRepository.findById(taskId).orElse(null);
        if (ref == null || ref.getRunId() == null || ref.getJobId() == null) return false;
        runRepository.lockJobForUpdate(ref.getJobId());
        PipelineRun run = runRepository.lockById(ref.getRunId()).orElse(null);
        PipelineTask locked = taskRepository.lockById(taskId).orElse(null);
        if (run == null || locked == null
                || !run.getId().equals(locked.getRunId())
                || !run.getJobId().equals(locked.getJobId())) return false;
        if (run.getBookPlan() == null && run.getBookOperation() == null && run.getLibraryScanRequestSnapshot() == null)
            return false;
        if (run.getStatus() == PipelineRunStatus.CANCELLING || run.getStatus() == PipelineRunStatus.CANCELLED)
            return false;
        if (run.getExecutionOwner() == null && !PipelineRunStatus.activeStatusNames().contains(run.getStatus().name()))
            return false;
        if (!PipelineTaskStatus.FAILED.name().equals(locked.getStatus())) return false;
        if (!ResumeCredential.grantRetry(locked)) return false;
        if (locked.getOrganizationOutcome() != null && Boolean.TRUE.equals(locked.getOrganizationOutcome().get("dispatchFailed"))) {
            var outcome = new LinkedHashMap<>(locked.getOrganizationOutcome());
            outcome.remove("dispatchFailed");
            locked.setOrganizationOutcome(outcome);
        }
        taskRepository.save(locked);
        return true;
    }

    /**
     * reset — 兼容接口，不再删除任何 Task/节点日志/Run。
     * 只清理 Job 的兼容状态投影（status → PENDING），使前端"重置"按钮语义成立。
     * 真实执行历史（Run/Task/NodeLogs）全部保留；Job 能否再次启动由活跃 Run 判断，
     * 与本投影无关。
     */
    @Transactional
    public void resetJob(UUID jobId) {
        PipelineJob j = jobRepository.findById(jobId).orElseThrow();
        j.setStatus(PipelineTaskStatus.PENDING.name());
        j.setErrorMessage(null);
        jobRepository.save(j);
        log.info("[PipelineJob] reset job {} → compat status PENDING (run history preserved)", jobId);
    }

    @Transactional
    public PipelineRunCancellationService.CancellationResult stopJob(UUID jobId) {
        runRepository.lockJobForUpdate(jobId)
                .orElseThrow(() -> new IllegalArgumentException("处理记录不存在"));
        var latest=runRepository.findFirstByJobIdOrderByCreatedAtDesc(jobId)
                .orElseThrow(() -> new IllegalStateException("尚无可取消的运行"));
        // The run cancellation service owns state changes, queued-file cancellation and event publication.
        // Never fake a stopped worker by changing only the job's display status.
        return cancellationService.cancel(latest.getId(), "用户停止本次处理");
    }

    @Transactional
    public void updateJob(UUID jobId, Map<String, Object> body) {
        PipelineJob j = jobRepository.findById(jobId).orElseThrow();
        // 运行中判断以权威 Run 状态为准（活跃 Run 存在时不可编辑）
        if (runService.hasActiveRun(jobId)) throw new IllegalStateException("运行中不可编辑");

        if (body.containsKey("name")) {
            String nn = ((String) body.get("name")).trim();
            if (jobRepository.existsByNameAndIdNot(nn, jobId)) throw new IllegalArgumentException("名称已存在");
            j.setName(nn);
        }
        if (body.containsKey("inputPathText")) j.setInputPathText((String) body.get("inputPathText"));
        if (body.containsKey("inputStorageNodeId")) {
            Object sid = body.get("inputStorageNodeId");
            j.setInputStorageNodeId(sid != null && !sid.toString().isBlank() ? UUID.fromString(sid.toString()) : null);
        }
        if (body.containsKey("triggerMode")) j.setTriggerMode(((String) body.get("triggerMode")).toUpperCase(Locale.ROOT));
        if (body.containsKey("cronExpression")) j.setCronExpression((String) body.get("cronExpression"));
        if (body.containsKey("intervalSeconds")) j.setIntervalSeconds(body.get("intervalSeconds") != null ? ((Number) body.get("intervalSeconds")).intValue() : null);
        if (body.containsKey("triggerConfig")) {
            @SuppressWarnings("unchecked")
            Map<String, Object> tc = (Map<String, Object>) body.get("triggerConfig");
            j.setTriggerConfig(tc);
        }
        if (body.containsKey("triggerEnabled")) j.setTriggerEnabled((Boolean) body.get("triggerEnabled"));
        // ★ I-6：作业级配置覆盖
        if (body.containsKey("jobConfigs")) {
            @SuppressWarnings("unchecked")
            Map<String, Object> jc = (Map<String, Object>) body.get("jobConfigs");
            j.setJobConfigs(jc);
        }
        jobRepository.save(j);
    }

    /**
     * 删除 Job — 明确级联顺序（单事务）：节点日志 → Tasks → Runs → Job。
     * <p>
     * 不删除关联 Asset 或媒体文件（与原接口行为一致）；若活跃 Run 存在则拒绝删除。
     */
    @Transactional
    public void deleteJob(UUID jobId, boolean deleteAssets, boolean deleteSourceFiles) {
        // Same parent lock as start/resolve: the active-run check and task resource
        // release cannot race a newly submitted run or a source selection commit.
        runRepository.lockJobForUpdate(jobId).orElseThrow();
        PipelineJob j = jobRepository.findById(jobId).orElseThrow();
        if (runService.hasActiveRun(jobId)) throw new IllegalStateException("运行中不可删除");
        List<PipelineTask> oldTasks = taskRepository.findByJobIdOrderByCreatedAtAsc(jobId);
        List<UUID> oldTaskIds = oldTasks.stream().map(PipelineTask::getId).toList();
        oldTaskIds.stream().sorted().forEach(taskImages::release);
        if (!oldTaskIds.isEmpty()) taskNodeLogRepository.deleteByTaskIdIn(oldTaskIds);
        taskRepository.deleteByJobId(jobId);
        runRepository.deleteByJobId(jobId);
        jobRepository.delete(j);
        log.info("[PipelineJob] Job {} deleted with all runs/tasks/logs (assets preserved)", jobId);
    }

    // ==================== 执行引擎（以 Run 快照为准） ====================

    /**
     * 执行 Run — PipelineRunExecutor 在 Run 创建事务提交后异步调用。
     * <p>
     * 执行全程以 {@link PipelineRun} 的配置快照为准：执行图、输入路径、
     * sourceFileAction、jobConfigs 均不从 PipelineJob 读取；Job 的后续修改
     * 只影响下一次 Run。
     */
    @Override
    public void executeRun(UUID runId) {
        try(var ignored=pluginRuntime.borrow()){executeProtectedRun(runId);}
    }
    private void executeProtectedRun(UUID runId) {
        var claim = runService.claimForExecution(runId);
        if (!claim.claimed()) return;
        try {
            executeClaimedRun(runId, claim, null);
        } finally {
            // Keep ownership through final aggregation and cancellation convergence, including errors.
            runService.releaseExecution(claim);
            drainQueuedResumes(runId);
        }
    }

    /**
     * 执行权释放后接手本 Run 中"已裁决待续跑"的任务。
     * 决策提交时若 Run 正被同作业其他任务占用，恢复请求就留在该任务行上；
     * 由这里的持权 worker 在其执行结束后接上，用户不必再点"继续任务"。
     * 换代失败只记录（标记保留，手动继续入口仍在），绝不影响本次执行结果。
     */
    private void drainQueuedResumes(UUID runId) {
        if (eventPublisher == null || runId == null) return;
        try {
            eventPublisher.publishEvent(new RunExecutionReleasedEvent(runId));
        } catch (RuntimeException e) {
            log.error("[PipelineRun] queued resume handover failed for run {}: {}", runId, e.getMessage());
        }
    }

    @Override
    public void executeResumedTask(UUID taskId, UUID runId) {
        executeBookTask(taskId, runId);
    }

    /** Resume exactly the requested file; never scan its siblings or allocate a node attempt. */
    public void executeBookTask(UUID taskId, UUID runId) {
        try(var ignored=pluginRuntime.borrow()){executeProtectedBookTask(taskId,runId);}
    }
    private void executeProtectedBookTask(UUID taskId,UUID runId) {
        var run=runRepository.findById(runId).orElseThrow(()->new IllegalArgumentException("运行不存在"));
        if(resolveExecutionStrategy(run)==null)
            throw new IllegalStateException("旧处理记录不能继续执行，请重新整理源文件");
        var claim=runService.claimForExecution(runId);
        if(!claim.claimed())return;
        try { executeClaimedRun(runId,claim,taskId); }
        finally { runService.releaseExecution(claim); drainQueuedResumes(runId); }
    }

    private void executeClaimedRun(UUID runId, PipelineRunService.RunExecutionClaim claim, UUID onlyTaskId) {
        // ★ DEV-06B.1：执行权领取 — 先前读取的 Run 实体可能已陈旧（worker 排队期间
        //   Run 被用户取消）。领取失败（CANCELLING/CANCELLED/其他终态）时 worker 直接
        //   静默退出：不把取消态误判为 FAILED、不做图解析/扫描/任何节点工作。
        if (!claim.claimed()) {
            log.info("[PipelineRun] Run {} not claimable (cancelled or terminal), worker exits without execution", runId);
            return;
        }
        // 领取成功：使用领取事务返回的权威实体继续（不用调用前的陈旧实体覆盖状态）
        PipelineRun run = claim.run();
        // ★ DEV-03.1：最外层异常边界 — 任何阶段（图解析/扫描/下载/Task 创建/插件执行）
        // 的异常都必须把 Run 终结为 FAILED，绝不留下 RUNNING Run
        // ★ DEV-06C.1：PipelineCancellationException 是协作式取消（非错误）——
        //   不标 FAILED、不写 errorMessage，只做取消收敛
        boolean cancellationFlow = false;
        try {
            executeRunInternal(run, claim.freshlyClaimed(), onlyTaskId);
        } catch (PipelineCancellationException e) {
            cancellationFlow = true;
            log.info("[PipelineRun] run {} cancelled at scheduling boundary ({}), converging",
                    runId, e.getStatus());
            try {
                cancellationService.tryCompleteCancellation(runId);
            } catch (Exception convergenceError) {
                log.error("[PipelineRun] cancellation convergence failed for run {}: {}",
                        runId, convergenceError.getMessage());
            }
        } catch (Exception e) {
            log.error("[PipelineRun] run {} execution failed with exception: {}", runId, e.getMessage(), e);
            try {
                runService.markRunFailed(runId, "执行异常: " + e.getMessage());
            } catch (Exception fallbackError) {
                log.error("[PipelineRun] markRunFailed also failed for run {}: {}", runId, fallbackError.getMessage());
            }
        } finally {
            // ★ DEV-06C.1：finally 先尝试取消收敛（把仍处 CANCELLING 的 Run 推进到
            //   CANCELLED，或把已请求取消但尚未收敛的 Run 收尾）；未处于取消流程时
            //   再做普通聚合。finalizeRun 对 CANCELLING/CANCELLED 均早退，双保险。
            try {
                var completion = cancellationService.tryCompleteCancellation(runId);
                if (completion.isTouched() && !completion.isCompleted()) {
                    cancellationFlow = true; // 仍有 RUNNING 子项，保持 CANCELLING
                }
            } catch (Exception convergenceError) {
                log.error("[PipelineRun] finally cancellation convergence failed for run {}: {}",
                        runId, convergenceError.getMessage());
            }
            if (!cancellationFlow) {
                // 统一最终聚合：所有文件处理完成（或异常退出）后 Run 才进入终态
                try {
                    runService.finalizeRun(runId);
                } catch (Exception e) {
                    log.error("[PipelineRun] finalizeRun failed for run {}: {}", runId, e.getMessage(), e);
                }
            }
        }
    }

    /**
     * executeRun 的实际执行体（异常由外层边界统一终结 Run）。
     * <p>
     * ★ DEV-06B.1：Run 的 QUEUED→RUNNING 转换已由 {@code claimForExecution} 在
     * 锁内原子完成，本方法不再使用调用前读取的陈旧实体无条件覆盖状态：
     * <ul>
     *   <li>freshlyClaimed=true（QUEUED 领取）：补发 RUNNING 事件 + Job 投影同步；</li>
     *   <li>freshlyClaimed=false（RUNNING 重入）：不覆盖 startedAt、不发重复事件；</li>
     *   <li>领取后状态仍非 RUNNING（并发取消恰好插队）：静默退出（markRunFailed
     *       与 finalizeRun 均尊重 CANCELLING/CANCELLED，不会复活取消态）。</li>
     * </ul>
     */
    private void executeRunInternal(PipelineRun run, boolean freshlyClaimed, UUID onlyTaskId) {
        // 并发窗口兜底：领取与执行之间 Run 被取消（CANCELLING）→ 不执行任何节点工作
        PipelineRun current = runRepository.findById(run.getId()).orElse(null);
        if (current == null || current.getStatus() != PipelineRunStatus.RUNNING) {
            log.info("[PipelineRun] Run {} status changed after claim ({}), worker exits",
                    run.getId(), current != null ? current.getStatus() : "GONE");
            return;
        }
        run = current;
        final PipelineRun effectiveRun = run;

        // ★ DEV-06C.1 检查点1：claim 成功后、图解析前
        cancellationGuard.throwIfCancellationRequested(effectiveRun.getId());

        if (freshlyClaimed) {
            // QUEUED → RUNNING 领取完成：补发事件 + Job 兼容投影（与旧语义一致）
            for (var listener : eventListeners) {
                listener.onRunStatusChanged(effectiveRun.getId(), effectiveRun.getJobId(),
                        PipelineRunStatus.RUNNING.name(), null);
            }
        }
        PipelineJob job = jobRepository.findById(effectiveRun.getJobId()).orElse(null);
        if (job == null) {
            failRun(effectiveRun, "Job not found: " + effectiveRun.getJobId());
            return;
        }
        if (freshlyClaimed && !PipelineTaskStatus.RUNNING.name().equals(job.getStatus())) {
            job.setStatus(PipelineTaskStatus.RUNNING.name());
            jobRepository.save(job);
        }

        var strategy = resolveExecutionStrategy(effectiveRun);
        if (strategy != null) {
            strategy.execute(effectiveRun, onlyTaskId);
            return;
        }

        throw new IllegalStateException("旧节点编排已退役，此记录仅供查看；请重新发起整理");
    }

    private com.unifiedmedia.cms.pipeline.run.RunExecutionStrategy resolveExecutionStrategy(PipelineRun run) {
        if (run == null) return null;
        if (executionStrategies != null) {
            for (var strategy : executionStrategies) {
                if (strategy.supports(run)) return strategy;
            }
            return null;
        }
        // 非 Spring 单测直接 new PipelineJobService(...) 时的兼容兜底
        if (run.getBookOperation() != null && bookOperations != null) {
            return new com.unifiedmedia.cms.product.BookOperationRunExecutionStrategy(
                    bookOperations, taskRepository, runService);
        }
        if (run.getBookPlan() != null && bookTasks != null) {
            return new com.unifiedmedia.cms.product.BookOrganizerRunExecutionStrategy(
                    bookTasks, storageNodeRepository, sourceScanner, taskRepository,
                    runRepository, runService, cancellationGuard, Math.max(1, batchWindow));
        }
        if (run.getLibraryScanRequestSnapshot() != null && libraryScanExecution != null) {
            return libraryScanExecution;
        }
        return null;
    }

    /**
     * 将 Run 标记为 FAILED（含 finishedAt 与 Job 兼容投影同步）。
     * <p>
     * ★ DEV-06C.1：不再直接写 Run 状态 —— 统一委托给
     * {@link PipelineRunService#markRunFailed}（对 CANCELLING/CANCELLED 早退，
     * 取消意图绝不会被错误信息覆盖；普通失败路径仍可靠进入 FAILED）。
     * 消除了旧私有 failRun 直接 {@code Run=FAILED} 覆盖 CANCELLING 的不安全路径。
     */
    private void failRun(PipelineRun run, String message) {
        runService.markRunFailed(run.getId(), message);
    }

    private MediaFormat extractFormatFromPath(String path) {
        if (path == null || !path.contains(".")) return MediaFormat.UNKNOWN;
        String ext = path.substring(path.lastIndexOf('.') + 1);
        return MediaFormat.fromExtension(ext);
    }

    // ==================== 查询 ====================

    private static final List<String> ATTENTION_JOB_STATUSES = List.of("FAILED", "PENDING", "QUEUED");

    public Map<String, Object> getJobsPaged(int page, int size, String search, String status, String sort) {
        Specification<PipelineJob> spec = (root, query, cb) -> {
            List<Predicate> predicates = new ArrayList<>();
            if (search != null && !search.isBlank()) {
                predicates.add(cb.like(root.get("name"), "%" + search + "%"));
            }
            if (status != null && !status.isBlank()) {
                predicates.add("ATTENTION".equals(status)
                        ? root.get("status").in(ATTENTION_JOB_STATUSES)
                        : cb.equal(root.get("status"), status));
            }
            return predicates.isEmpty() ? null : cb.and(predicates.toArray(new Predicate[0]));
        };

        Sort sortObj = Sort.by(Sort.Direction.DESC, "createdAt");
        int safePage = Math.max(page, 1);
        Page<PipelineJob> pageResult = jobRepository.findAll(spec, PageRequest.of(safePage - 1, size, sortObj));

        return Map.of("items", pageResult.getContent().stream().map(this::toResponse).toList(),
                "total", pageResult.getTotalElements(),
                "page", page, "size", size);
    }

    public Map<String, Object> getPendingCount() {
        long failed = jobRepository.countByStatus(PipelineTaskStatus.FAILED.name());
        long pending = jobRepository.countByStatusIn(ATTENTION_JOB_STATUSES.stream().filter(s -> !"FAILED".equals(s)).toList());
        return Map.of("failed", failed, "pending", pending, "total", failed + pending);
    }

    public Optional<PipelineJobResponse> getJob(UUID id) {
        return jobRepository.findById(id).map(this::toResponse);
    }

    private PipelineJobResponse toResponse(PipelineJob job) {
        return PipelineJobResponse.from(
                job,
                sensitiveSanitizer.sanitize(job.getTriggerConfig()),
                sensitiveSanitizer.sanitize(job.getJobConfigs()));
    }
}
