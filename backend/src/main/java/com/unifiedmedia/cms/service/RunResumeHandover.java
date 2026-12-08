package com.unifiedmedia.cms.service;

import com.unifiedmedia.cms.entity.PipelineRun;
import com.unifiedmedia.cms.entity.PipelineTask;
import com.unifiedmedia.cms.pipeline.core.PipelineTaskStatus;
import com.unifiedmedia.cms.pipeline.run.PipelineRunService;
import com.unifiedmedia.cms.repository.PipelineTaskRepository;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Service;

import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Supplier;

/**
 * 裁决提交与恢复派发之间的交接。
 *
 * <p><b>问题</b>：一次作业只有一个 Run，而同一个 Run 可能同时挂着多个待裁决任务。
 * 用户先裁决任务 A，Run 被激活并开始执行 A；此后裁决任务 B 时，激活检查看到
 * Run 仍持有执行权（{@code executionOwner}），只能拒绝 —— 前端拿到的就是
 * "本次运行仍在收尾"（/skip 503、/resume 409），必须由用户反复点"继续任务"。
 *
 * <p><b>契约</b>：恢复的授权不是"任务行看起来变过"，而是
 * {@link ResumeCredential 续跑凭据}：
 * <ul>
 *   <li>裁决命令在同一事务内 {@code grant}，凭据绑定当时的等待阶段；</li>
 *   <li>本类只领取<b>持有凭据</b>的任务；队列预读只是候选，领取前必须在
 *       Job→Run→Task 锁内重验"行上的凭据仍有效、仍是候选那一张"并原子
 *       {@code consume} —— 预读到加锁之间被即时派发消费、被新裁决替换或
 *       阶段前移的候选一律作废，不清行上新的合法凭据；</li>
 *   <li>执行进入下一等待阶段时 {@code invalidate} —— 没被确认的新等待不会被续跑。</li>
 * </ul>
 * 因此这里既不比较更新时间，也不比较尝试号或结果哈希：同一任务的多轮裁决各自
 * 拥有不同的凭据 id，天然可以各领一次；同一次裁决被重复写回也只有同一张凭据，
 * 消费后不再成立。
 *
 * <p><b>收割到队列为空，不设固定轮数</b>：正常作业一个 Run 可以挂任意多个已裁决
 * 任务（批量十本以上是正常数据），所以循环条件是"队列里还有本次没收过凭据的任务"，
 * 而不是数到某个常数就停 —— 固定上限会把第 N+1 个任务晾在队列里，而嵌套 drain
 * 又被重入占位挡住，那个任务就再没有后续派发。
 *
 * <p>失败处理分两种，都不隐藏错误：
 * <ul>
 *   <li><b>激活失败</b>（Run 仍被占用、已取消等）→ 本次收割到此为止，凭据保留
 *       （没有被消费）：此刻确实无法接手，Run 的下一个持权 worker 释放执行权后还会
 *       再收割，前端的"继续任务"入口也仍然可用；</li>
 *   <li><b>执行抛错</b> → 该任务已离开队列（凭据已在接管时消费，失败原因落在任务/Run
 *       自身），其余任务彼此独立，继续接手 —— 否则单个文件的失败会让整批卡住不动。</li>
 * </ul>
 */
@Slf4j
@Service
public class RunResumeHandover {

    private final PipelineTaskRepository taskRepository;
    private final PipelineRunService runService;
    private final Supplier<ResumedTaskExecutor> executorSupplier;
    private final List<TaskResumePreparation> preparations;

    /** 同一 Run 正在收割；嵌套与并发调用直接返回，保证每个凭据只被领取一次。 */
    private final Set<UUID> drainingRuns = ConcurrentHashMap.newKeySet();

    @Autowired
    public RunResumeHandover(PipelineTaskRepository taskRepository,
                             PipelineRunService runService,
                             ResumedTaskExecutor taskExecutor,
                             List<TaskResumePreparation> preparations) {
        this.taskRepository = taskRepository;
        this.runService = runService;
        this.executorSupplier = () -> taskExecutor;
        this.preparations = (preparations == null || preparations.isEmpty())
                ? TaskResumePreparations.defaults()
                : List.copyOf(preparations);
    }

    /** 兼容旧单测直调构造器（传入 ObjectProvider<PipelineJobService>）。 */
    public RunResumeHandover(PipelineTaskRepository taskRepository,
                             PipelineRunService runService,
                             ObjectProvider<PipelineJobService> jobs) {
        this.taskRepository = taskRepository;
        this.runService = runService;
        this.executorSupplier = () -> {
            if (jobs == null) return null;
            PipelineJobService service = jobs.getIfAvailable();
            return service == null ? null : service::executeBookTask;
        };
        this.preparations = TaskResumePreparations.defaults();
    }

    /** 监听执行权释放事件（同步触发），避免 PipelineJobService 反向依赖本类成环。 */
    @EventListener
    public void onRunExecutionReleased(RunExecutionReleasedEvent event) {
        if (event != null && event.runId() != null) {
            drain(event.runId());
        }
    }

    /**
     * 该任务是否可以续跑：停在待裁决（或已排队重试的失败任务），且持有与当前阶段相符的续跑凭据。
     * 未确认的等待（无凭据）或已被接管的等待（凭据已消费）都不算。
     */
    public static boolean awaitsResume(PipelineTask task) {
        return task != null
                && (PipelineTaskStatus.PENDING_ARBITRATION.name().equals(task.getStatus())
                    || PipelineTaskStatus.FAILED.name().equals(task.getStatus()))
                && ResumeCredential.holds(task);
    }

    /** 该 Run 中可以接手续跑的任务（按创建顺序；不含未确认或非待裁决/排队重试的同 Run 任务）。 */
    public List<UUID> queuedResumeTaskIds(UUID runId) {
        return queuedResumeTasks(runId).stream().map(PipelineTask::getId).toList();
    }

    private List<PipelineTask> queuedResumeTasks(UUID runId) {
        if (runId == null) return List.of();
        return java.util.stream.Stream.concat(
                        taskRepository.findByRunIdAndStatusIn(runId, List.of(PipelineTaskStatus.PENDING_ARBITRATION.name())).stream(),
                        taskRepository.findByRunIdAndStatusIn(runId, List.of(PipelineTaskStatus.FAILED.name())).stream())
                .filter(RunResumeHandover::awaitsResume)
                .sorted(Comparator.comparing(PipelineTask::getCreatedAt,
                        Comparator.nullsLast(Comparator.naturalOrder())))
                .toList();
    }

    /**
     * 接手当前 Run 里已确认、尚未被领取的裁决 —— 必须在该 Run 的执行权**已释放**后调用，
     * 否则激活仍会撞上执行权冲突。返回本次真正接手续跑的任务数。
     *
     * <p>循环条件是"队列里还有本次没收过凭据的任务"，直到队列为空；不设固定轮数上限，
     * 批量任务不会因为数到常数而被留在队列里。每轮都重新读队列，因此接手期间新提交的
     * 裁决（新凭据）也会被同一轮收割接上。
     *
     * <p>只在内部循环里调用 {@code PipelineJobService#executeBookTask}（同步执行），
     * 不再经由异步派发，避免与线程池拒绝/重复提交纠缠；嵌套执行结束时触发的
     * 再次收割由 {@code drainingRuns} 直接挡掉，接棒由本循环自己完成。
     */
    public int drain(UUID runId) {
        if (runId == null || !drainingRuns.add(runId)) return 0;
        int resumed = 0;
        // 本次收割已经尝试领取过的凭据 id。消费本身在激活事务内落库，正常情况下队列里
        // 不会再看到它；这里按凭据而不是按任务记，纯粹是"同一张凭据绝不领第二次"的兜底，
        // 也避免异常数据（凭据被写回）或失效候选造成原地空转。
        Set<String> consumed = new HashSet<>();
        try {
            while (true) {
                PipelineTask next = firstQueuedOutside(runId, consumed);
                if (next == null) break;
                String credentialId = ResumeCredential.idOf(next);
                Outcome outcome = resumeOnce(next.getId(), credentialId);
                consumed.add(credentialId);
                if (outcome == Outcome.STALE_CREDENTIAL) {
                    // 失效候选：预读快照在加锁前已被即时派发消费 / 被新裁决替换 / 阶段前移。
                    // 不激活、不清行上新的合法凭据，也不就此停止 —— 重新核对当前队列，
                    // 新凭据（若有）会被下一轮接上；同一张凭据绝不试第二次。
                    continue;
                }
                if (outcome == Outcome.NOT_TAKEN_OVER) break;
                resumed++;
                // EXECUTION_FAILED：该任务已离开待续跑队列，失败原因落在任务/Run 自身，
                // 其余任务彼此独立 —— 继续接手，避免一个文件的失败让整批停在原地。
            }
            reportRemaining(runId);
            return resumed;
        } catch (RuntimeException e) {
            // 收割器自身异常不能影响已释放执行权的正常返回；凭据保留在任务行上，用户可手动继续。
            log.error("[RunResumeHandover] queued resume drain failed for run {}: {}", runId, e.getMessage());
            return resumed;
        } finally {
            drainingRuns.remove(runId);
        }
    }

    /** 队列里第一个持有没有被本次收割消费过的凭据的任务；没有则为 null。 */
    private PipelineTask firstQueuedOutside(UUID runId, Set<String> consumed) {
        for (PipelineTask task : queuedResumeTasks(runId)) {
            String credentialId = ResumeCredential.idOf(task);
            if (credentialId == null || consumed.contains(credentialId)) continue;
            return task;
        }
        return null;
    }

    /**
     * 收割结束后仍有待续跑任务时留痕：这说明此刻确实接手不了（激活失败），
     * 凭据留在任务行上，由该 Run 下一次释放执行权时的收割或用户手动继续接手。
     */
    private void reportRemaining(UUID runId) {
        int remaining = queuedResumeTaskIds(runId).size();
        if (remaining > 0) {
            log.warn("[RunResumeHandover] run {} still has {} confirmed task(s) awaiting resume; "
                            + "they keep their resume credential and are taken over by the next release "
                            + "of the execution (or by an explicit continue)",
                    runId, remaining);
        }
    }

    /** 单个任务的接手结果。 */
    private enum Outcome {
        /** 已接上并执行完（执行可能以任务自身 FAILED 结束，那是任务的状态，不影响后续任务）。 */
        TAKEN_OVER,
        /** 已接上，但执行过程抛错：任务已离开队列，剩余任务仍应继续。 */
        EXECUTION_FAILED,
        /** 本次没能接上（Run 仍被占用、已取消、执行器不可用等）：凭据保留，停止本次收割。 */
        NOT_TAKEN_OVER,
        /**
         * 候选凭据在加锁前已失效（被即时派发消费 / 被新裁决替换 / 阶段前移）：
         * 未激活、未消费任何新凭据，收割须重新核对队列而不是就此停止。
         */
        STALE_CREDENTIAL
    }

    private Outcome resumeOnce(UUID taskId, String expectedCredentialId) {
        ResumedTaskExecutor executor = executorSupplier.get();
        if (executor == null) {
            log.warn("[RunResumeHandover] queued resume for task {} deferred: executor unavailable", taskId);
            return Outcome.NOT_TAKEN_OVER;
        }
        PipelineRun activated;
        try {
            activated = runService.activateRunForResume(taskId, task -> {
                // 领取的权威校验：带着队列预读的凭据身份进 Job→Run→Task 锁，在任务改
                // PENDING 之前确认行上的凭据仍有效、仍是选中的那一张，然后原子消费；
                // 失效/被替换则抛出，激活整体回退，不清行上新的合法凭据。
                String previousStatus = task.getStatus();
                String waitingKind = ResumeCredential.waitingKind(task);
                TaskResumePreparation preparation = preparations.stream()
                        .filter(p -> p.supports(task, previousStatus, waitingKind))
                        .findFirst()
                        .orElse(null);
                ResumeCredential.verifyAndConsume(task, expectedCredentialId);
                task.setStatus(PipelineTaskStatus.PENDING.name());
                if (preparation != null) {
                    preparation.prepare(task, waitingKind);
                }
            });
        } catch (ResumeCredential.StaleResumeCredentialException stale) {
            log.info("[RunResumeHandover] queued resume candidate for task {} is stale: {}; re-checking the queue",
                    taskId, stale.getMessage());
            return Outcome.STALE_CREDENTIAL;
        } catch (RuntimeException e) {
            log.warn("[RunResumeHandover] queued resume for task {} left pending: {}", taskId, e.getMessage());
            return Outcome.NOT_TAKEN_OVER;
        }
        log.info("[RunResumeHandover] queued resume taken over once for task {} (run {})",
                taskId, activated.getId());
        try {
            executor.executeResumedTask(taskId, activated.getId());
            return Outcome.TAKEN_OVER;
        } catch (RuntimeException e) {
            // 不重试同一任务（一次收割里绝不重复执行），但也不因此放弃其余任务。
            log.error("[RunResumeHandover] resumed task {} failed during execution, "
                    + "continuing with the remaining queued tasks: {}", taskId, e.getMessage());
            return Outcome.EXECUTION_FAILED;
        }
    }
}
