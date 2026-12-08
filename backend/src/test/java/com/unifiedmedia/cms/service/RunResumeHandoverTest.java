package com.unifiedmedia.cms.service;

import com.unifiedmedia.cms.entity.PipelineRun;
import com.unifiedmedia.cms.entity.PipelineTask;
import com.unifiedmedia.cms.pipeline.core.PipelineTaskStatus;
import com.unifiedmedia.cms.pipeline.core.ScrapeStatus;
import com.unifiedmedia.cms.pipeline.run.PipelineRunService;
import com.unifiedmedia.cms.repository.PipelineTaskRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.Mock;
import org.mockito.MockitoAnnotations;
import org.springframework.beans.factory.ObjectProvider;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 裁决提交与恢复派发的交接时序回归。
 *
 * <p>真实故障：一个作业只有一个 Run，多个任务同时待裁决时，用户裁决任务 A 后 Run
 * 已在执行 A；此时裁决任务 B 的提交后派发看到 Run 仍持有执行权，只能拒绝
 * （/skip 503、/resume 409「本次运行仍在收尾」），必须由用户反复点「继续任务」。
 *
 * <p>恢复的授权是 {@link ResumeCredential}：由裁决命令发出、接管时消费、进入下一
 * 等待阶段时失效。本测试用可变列表模拟"数据库里的任务行"，激活即执行真实回调
 * （消费凭据并离开待裁决），因此能真正击中"只续跑一次""未确认不得续跑"
 * "同一任务的新裁决仍可续跑"三点，而不是只断言方法被调用。
 */
class RunResumeHandoverTest {

    @Mock private PipelineTaskRepository taskRepository;
    @Mock private PipelineRunService runService;
    @Mock private PipelineJobService jobService;
    @Mock private ObjectProvider<PipelineJobService> jobs;

    private final UUID runId = UUID.randomUUID();
    private RunResumeHandover handover;

    @BeforeEach
    void setUp() {
        MockitoAnnotations.openMocks(this);
        when(jobs.getIfAvailable()).thenReturn(jobService);
        handover = new RunResumeHandover(taskRepository, runService, jobs);
    }

    // ── 凭据识别 ──────────────────────────────────────────────────────────

    @Test
    void onlyTasksHoldingACredentialForTheirCurrentWaitingPhaseCountAsQueued() {
        var decided = waiting(0);
        var undecided = awaitWithoutDecision(1);
        var alreadyRunning = waiting(2);
        alreadyRunning.setStatus(PipelineTaskStatus.RUNNING.name());
        var staleCredential = waiting(3);
        // 上一阶段的凭据被带到了新的等待阶段（例如封面待选）：阶段不符，不算授权
        staleCredential.setOrganizationOutcome(Map.of("waiting", Map.of("kind", "COVER")));

        when(taskRepository.findByRunIdAndStatusIn(runId, List.of(PipelineTaskStatus.PENDING_ARBITRATION.name())))
                .thenReturn(List.of(undecided, staleCredential, decided));

        assertThat(handover.queuedResumeTaskIds(runId)).containsExactly(decided.getId());
        assertThat(RunResumeHandover.awaitsResume(decided)).isTrue();
        assertThat(decided.isResumeQueued()).isTrue();
        assertThat(RunResumeHandover.awaitsResume(undecided)).isFalse();
        assertThat(undecided.isResumeQueued()).isFalse();
        assertThat(RunResumeHandover.awaitsResume(alreadyRunning)).isFalse();
        assertThat(alreadyRunning.isResumeQueued()).isFalse();
        assertThat(RunResumeHandover.awaitsResume(staleCredential)).isFalse();
        assertThat(staleCredential.isResumeQueued()).isFalse();
        assertThat(RunResumeHandover.awaitsResume(null)).isFalse();
    }

    @Test
    void aRunWithOnlyUndecidedTasksIsNeverResumed() {
        var undecided = awaitWithoutDecision(0);
        when(taskRepository.findByRunIdAndStatusIn(runId, List.of(PipelineTaskStatus.PENDING_ARBITRATION.name())))
                .thenReturn(List.of(undecided));

        assertThat(handover.drain(runId)).isZero();
        verify(runService, never()).activateRunForResume(any(), any());
        verify(jobService, never()).executeBookTask(any(), any());
    }

    // ── 交接：每张凭据只兑现一次 ────────────────────────────────────────────

    @Test
    void drainTakesOverEveryConfirmedTaskExactlyOnceInCreationOrder() {
        var first = waiting(0);
        var second = waiting(1);
        var rows = new ArrayList<>(List.of(second, first));   // 故意乱序，验证按创建时间
        var executed = new ArrayList<UUID>();
        activateRemovingFrom(rows);

        doAnswer(call -> {
            executed.add(call.getArgument(0));
            return null;
        }).when(jobService).executeBookTask(any(), eq(runId));

        assertThat(handover.drain(runId)).isEqualTo(2);
        assertThat(executed).containsExactly(first.getId(), second.getId());
        verify(jobService, times(2)).executeBookTask(any(), eq(runId));

        // 再收割一次：凭据都已消费，不得重复执行
        assertThat(handover.drain(runId)).isZero();
        verify(jobService, times(2)).executeBookTask(any(), eq(runId));
    }

    @Test
    void aTaskConfirmedWhileThePreviousOneRunsIsPickedUpByTheSameDrain() {
        var first = waiting(0);
        var rows = new ArrayList<>(List.of(first));
        var executed = new ArrayList<UUID>();
        var late = waiting(1);
        var lateSubmitted = new AtomicBoolean();
        activateRemovingFrom(rows);

        doAnswer(call -> {
            executed.add(call.getArgument(0));
            if (lateSubmitted.compareAndSet(false, true)) rows.add(late);
            return null;
        }).when(jobService).executeBookTask(any(), eq(runId));

        assertThat(handover.drain(runId)).isEqualTo(2);
        assertThat(executed).containsExactly(first.getId(), late.getId());
    }

    // ── 失败边界：不隐藏错误、凭据保留、可手动继续 ────────────────────────────

    @Test
    void activationConflictStopsTheDrainAndKeepsTheCredential() {
        var queued = waiting(0);
        var before = ResumeCredential.idOf(queued);
        when(taskRepository.findByRunIdAndStatusIn(runId, List.of(PipelineTaskStatus.PENDING_ARBITRATION.name())))
                .thenReturn(List.of(queued));
        when(runService.activateRunForResume(any(), any())).thenThrow(
                new PipelineRunService.ActiveRunExistsException("本次运行仍在收尾，请稍后再试"));

        assertThat(handover.drain(runId)).isZero();
        verify(jobService, never()).executeBookTask(any(), any());
        // 没被接管就不消费：凭据原样保留，页面的手动继续入口继续有效
        assertThat(ResumeCredential.idOf(queued)).isEqualTo(before);
        assertThat(RunResumeHandover.awaitsResume(queued)).isTrue();
    }

    @Test
    void executionFailureDoesNotExecuteTheSameTaskTwice() {
        var first = waiting(0);
        var rows = new ArrayList<>(List.of(first));
        activateRemovingFrom(rows);
        doAnswer(call -> {
            throw new IllegalStateException("执行中断");
        }).when(jobService).executeBookTask(any(), eq(runId));

        // 已接手（凭据已消费、任务已离开队列），但同一次收割里绝不重试同一任务
        assertThat(handover.drain(runId)).isEqualTo(1);
        verify(jobService, times(1)).executeBookTask(any(), eq(runId));
        assertThat(ResumeCredential.idOf(first)).isNull();
    }

    @Test
    void oneFailedExecutionDoesNotStrandTheRestOfTheBatch() {
        var tasks = new ArrayList<PipelineTask>();
        for (int i = 0; i < 6; i++) tasks.add(waiting(i));
        var rows = new ArrayList<>(tasks);
        var executed = new ArrayList<UUID>();
        activateRemovingFrom(rows);

        doAnswer(call -> {
            UUID taskId = call.getArgument(0);
            executed.add(taskId);
            // 第三个文件在 begin 之前就失败（例如文件不可读）：执行抛错，但凭据已消费
            if (taskId.equals(tasks.get(2).getId())) throw new IllegalStateException("待恢复文件已不可读取");
            return null;
        }).when(jobService).executeBookTask(any(), eq(runId));

        assertThat(handover.drain(runId)).isEqualTo(6);
        assertThat(executed).containsExactlyElementsOf(tasks.stream().map(PipelineTask::getId).toList());
        assertThat(handover.queuedResumeTaskIds(runId)).isEmpty();
    }

    // ── 批量：收割到队列为空，不设固定轮数 ──────────────────────────────────

    @Test
    void nineConfirmedTasksAreAllTakenOverExactlyOnceInTheProbeShape() {
        // 复核探针的原始形状：9 个已确认任务，且每次执行结束都会触发一次嵌套 drain。
        // 旧实现在第 8 轮停下，第 9 个任务留在队列里且没有后续派发。
        var tasks = new ArrayList<PipelineTask>();
        for (int i = 0; i < 9; i++) tasks.add(waiting(i));
        var rows = new ArrayList<>(tasks);
        var executed = new ArrayList<UUID>();
        var nestedDrained = new AtomicInteger();
        activateRemovingFrom(rows);

        doAnswer(call -> {
            executed.add(call.getArgument(0));
            // 真实执行链路：任务结束 finally 里再收割一次，必须被重入占位挡住；
            // 接棒由外层循环自己完成。
            nestedDrained.addAndGet(handover.drain(runId));
            return null;
        }).when(jobService).executeBookTask(any(), eq(runId));

        assertThat(handover.drain(runId)).isEqualTo(9);
        assertThat(executed).containsExactlyElementsOf(tasks.stream().map(PipelineTask::getId).toList());
        verify(jobService, times(9)).executeBookTask(any(), eq(runId));
        assertThat(nestedDrained.get()).isZero();
        assertThat(handover.queuedResumeTaskIds(runId)).isEmpty();
        assertThat(handover.drain(runId)).isZero();
        verify(jobService, times(9)).executeBookTask(any(), eq(runId));
    }

    @Test
    void aThirteenTaskBatchIncludingADecisionSubmittedMidwayRunsEachTaskExactlyOnce() {
        var tasks = new ArrayList<PipelineTask>();
        for (int i = 0; i < 12; i++) tasks.add(waiting(i));
        var rows = new ArrayList<>(tasks);
        var executed = new ArrayList<UUID>();
        var lateSubmitted = new AtomicBoolean();
        var late = waiting(30);
        activateRemovingFrom(rows);

        doAnswer(call -> {
            executed.add(call.getArgument(0));
            if (executed.size() == 10 && lateSubmitted.compareAndSet(false, true)) rows.add(late);
            return null;
        }).when(jobService).executeBookTask(any(), eq(runId));

        assertThat(handover.drain(runId)).isEqualTo(13);
        assertThat(executed).containsExactlyElementsOf(
                java.util.stream.Stream.concat(tasks.stream(), java.util.stream.Stream.of(late))
                        .map(PipelineTask::getId).toList());
        assertThat(handover.queuedResumeTaskIds(runId)).isEmpty();
    }

    @Test
    void theSameCredentialReappearingIsNotTakenOverTwiceWithinTheSameDrain() {
        var first = waiting(0);
        var credentialId = ResumeCredential.idOf(first);
        var rows = new ArrayList<>(List.of(first));
        var executed = new ArrayList<UUID>();
        var reappeared = new AtomicBoolean();
        activateRemovingFrom(rows);

        doAnswer(call -> {
            executed.add(call.getArgument(0));
            // 异常数据：同一张凭据被原样写回任务行，没有任何新裁决
            if (reappeared.compareAndSet(false, true)) {
                first.setStatus(PipelineTaskStatus.PENDING_ARBITRATION.name());
                first.setResumeRequest(Map.of("id", credentialId, "waitingKind", "SOURCE"));
                rows.add(first);
            }
            return null;
        }).when(jobService).executeBookTask(any(), eq(runId));

        // 同一张凭据只兑现一次：终止条件来自凭据 id，不是固定轮数，也不会空转
        assertThat(handover.drain(runId)).isEqualTo(1);
        assertThat(executed).containsExactly(first.getId());
        assertThat(ResumeCredential.idOf(first)).isEqualTo(credentialId);
        assertThat(handover.queuedResumeTaskIds(runId)).containsExactly(first.getId());
    }

    // ── 多轮裁决：同一任务的新一轮确认必须重新接手 ────────────────────────────

    @Test
    void aNewCredentialOnTheSameTaskIsTakenOverAgainAfterItsRoundFinished() {
        // 真实时序：图书流程允许同一任务逐源暂停。A 第一轮确认 → 接管执行 → 又因新来源暂停；
        // B 正在被同一 drain 执行时，用户提交 A 的新确认（服务端只会排队）。
        var a = waiting(0);
        var b = waiting(1);
        var rows = new ArrayList<>(List.of(a, b));
        var executed = new ArrayList<UUID>();
        var secondConfirmed = new AtomicBoolean();
        activateRemovingFrom(rows);

        doAnswer(call -> {
            UUID taskId = call.getArgument(0);
            executed.add(taskId);
            if (taskId.equals(b.getId()) && secondConfirmed.compareAndSet(false, true)) {
                // 同一任务、新一轮裁决：新的等待阶段 + 新凭据
                a.setStatus(PipelineTaskStatus.PENDING_ARBITRATION.name());
                a.setOrganizationOutcome(Map.of("waiting", Map.of("kind", "SOURCE", "source", "source-b")));
                assertThat(ResumeCredential.grant(a)).isTrue();
                rows.add(a);
            }
            return null;
        }).when(jobService).executeBookTask(any(), eq(runId));

        assertThat(handover.drain(runId)).isEqualTo(3);
        assertThat(executed).containsExactly(a.getId(), b.getId(), a.getId());
        assertThat(handover.queuedResumeTaskIds(runId)).isEmpty();
    }

    @Test
    void cancellingTheRunMidBatchStopsTheDrainAndKeepsTheRestConfirmed() {
        var tasks = new ArrayList<PipelineTask>();
        for (int i = 0; i < 9; i++) tasks.add(waiting(i));
        var rows = new ArrayList<>(tasks);
        var executed = new ArrayList<UUID>();
        var cancelled = new AtomicBoolean();

        when(taskRepository.findByRunIdAndStatusIn(runId, List.of(PipelineTaskStatus.PENDING_ARBITRATION.name())))
                .thenAnswer(call -> List.copyOf(rows));
        when(runService.activateRunForResume(any(), any())).thenAnswer(call -> {
            if (cancelled.get()) {
                throw new IllegalStateException("Run " + runId + " 已取消（CANCELLED），不能 resume");
            }
            UUID taskId = call.getArgument(0);
            var row = rows.stream().filter(r -> r.getId().equals(taskId)).findFirst().orElseThrow();
            ((java.util.function.Consumer<PipelineTask>) call.getArgument(1)).accept(row);
            rows.remove(row);
            return PipelineRun.builder().id(runId).build();
        });
        doAnswer(call -> {
            executed.add(call.getArgument(0));
            // 第 4 个任务执行期间用户取消该 Run
            if (executed.size() == 4) cancelled.set(true);
            return null;
        }).when(jobService).executeBookTask(any(), eq(runId));

        assertThat(handover.drain(runId)).isEqualTo(4);
        assertThat(executed).hasSize(4);
        // 取消后不得继续接手；剩余任务保留凭据，用户解除后可继续，不会被静默吞掉
        assertThat(handover.queuedResumeTaskIds(runId)).hasSize(5);
        verify(jobService, times(4)).executeBookTask(any(), eq(runId));
    }

    @Test
    void nestedDrainFromTheNestedExecutionDoesNothing() {
        var first = waiting(0);
        var second = waiting(1);
        var rows = new ArrayList<>(List.of(first, second));
        var executed = new ArrayList<UUID>();
        var nestedResult = new AtomicInteger(-1);
        activateRemovingFrom(rows);

        doAnswer(call -> {
            executed.add(call.getArgument(0));
            // 嵌套执行结束时同样会触发收割：必须直接返回，不能重入
            nestedResult.set(handover.drain(runId));
            return null;
        }).when(jobService).executeBookTask(any(), eq(runId));

        assertThat(handover.drain(runId)).isEqualTo(2);
        assertThat(nestedResult.get()).isZero();
        assertThat(executed).containsExactly(first.getId(), second.getId());
    }

    // ── 领取的权威校验：队列预读的候选在加锁前失效/被替换 ────────────────────────

    @Test
    void aCandidateConsumedByTheImmediateDispatchBeforeActivationIsNotResumed() {
        // 复核 P2-1 反例：handover 读到候选快照（C1，来源等待），控制器即时派发先消费 C1，
        // 其 worker 把任务推进到未确认的封面等待后释放执行权 → 旧候选不得激活、不得执行；
        // 收割重新核对当前队列（无凭据的新阶段不可续跑）后正常收尾。
        var current = waiting(0);
        var snapshot = staleSnapshotOf(current);          // 队列预读返回的旧快照（持有 C1）
        // 预读后、加锁前：C1 已被即时派发消费，任务停在未确认的封面等待
        ResumeCredential.consume(current);
        current.setOrganizationOutcome(Map.of("waiting", Map.of("kind", "COVER")));

        var reads = new AtomicInteger();
        var executed = new ArrayList<UUID>();
        when(taskRepository.findByRunIdAndStatusIn(runId, List.of(PipelineTaskStatus.PENDING_ARBITRATION.name())))
                .thenAnswer(call -> reads.getAndIncrement() == 0
                        ? List.of(snapshot)
                        : List.of(current).stream().filter(RunResumeHandover::awaitsResume).toList());
        when(runService.activateRunForResume(any(), any())).thenAnswer(call -> {
            // 真实激活把回调作用在**当前行**上：校验必须在这里击穿（C1 已不在行上）
            ((java.util.function.Consumer<PipelineTask>) call.getArgument(1)).accept(current);
            return PipelineRun.builder().id(runId).build();
        });
        doAnswer(call -> {
            executed.add(call.getArgument(0));
            return null;
        }).when(jobService).executeBookTask(any(), eq(runId));

        assertThat(handover.drain(runId)).isZero();
        assertThat(executed).isEmpty();
        verify(jobService, never()).executeBookTask(any(), any());
        // 未确认的封面等待原样停住：既没被改成 PENDING，也没有获得任何凭据
        assertThat(current.getStatus()).isEqualTo(PipelineTaskStatus.PENDING_ARBITRATION.name());
        assertThat(ResumeCredential.idOf(current)).isNull();
        assertThat(RunResumeHandover.awaitsResume(current)).isFalse();
    }

    @Test
    void aReplacedCredentialIsNotConsumedByTheStaleCandidateButTheNewDecisionStillResumes() {
        // 复核 P2-1 反例：预读候选 C1，加锁前用户在同一等待阶段提交了新一轮裁决，
        // 行上凭据已是 C2 → 旧候选不能消费 C2；收割重新核对队列后按 C2 接上，且只执行一次。
        var current = waiting(0);
        var snapshot = staleSnapshotOf(current);          // 队列预读返回的旧快照（持有 C1）
        // 预读后、加锁前：新一轮裁决替换凭据（C1 → C2，等待阶段不变）
        assertThat(ResumeCredential.grant(current)).isTrue();
        String c2 = ResumeCredential.idOf(current);

        var reads = new AtomicInteger();
        var executed = new ArrayList<UUID>();
        var activationAttempts = new ArrayList<String>();
        when(taskRepository.findByRunIdAndStatusIn(runId, List.of(PipelineTaskStatus.PENDING_ARBITRATION.name())))
                .thenAnswer(call -> reads.getAndIncrement() == 0
                        ? List.of(snapshot)
                        : List.of(current).stream().filter(RunResumeHandover::awaitsResume).toList());
        when(runService.activateRunForResume(any(), any())).thenAnswer(call -> {
            // 每次尝试进入回调前的行状态：旧候选必须在这里被拒，C2 原样留在行上
            activationAttempts.add(current.getStatus() + "/" + ResumeCredential.idOf(current));
            ((java.util.function.Consumer<PipelineTask>) call.getArgument(1)).accept(current);
            return PipelineRun.builder().id(runId).build();
        });
        doAnswer(call -> {
            executed.add(call.getArgument(0));
            return null;
        }).when(jobService).executeBookTask(any(), eq(runId));

        assertThat(handover.drain(runId)).isEqualTo(1);
        assertThat(executed).containsExactly(current.getId());
        verify(jobService, times(1)).executeBookTask(any(), eq(runId));
        // 第一次尝试因候选是 C1 被拒且未清掉 C2；第二次按 C2 领取并恰好消费一次
        assertThat(activationAttempts).containsExactly(
                PipelineTaskStatus.PENDING_ARBITRATION.name() + "/" + c2,
                PipelineTaskStatus.PENDING_ARBITRATION.name() + "/" + c2);
        assertThat(ResumeCredential.idOf(current)).isNull();
        assertThat(handover.queuedResumeTaskIds(runId)).isEmpty();
    }

    @Test
    void documentPurposeTaskIsTakenOverClearingWaitingWithoutSettingScrapeStatus() {
        PipelineTask purpose = PipelineTask.builder()
                .id(UUID.randomUUID())
                .status(PipelineTaskStatus.PENDING_ARBITRATION.name())
                .scrapeStatus("PENDING")
                .createdAt(LocalDateTime.of(2026, 11, 25, 19, 0))
                .updatedAt(LocalDateTime.of(2026, 11, 25, 19, 0))
                .currentAttemptNo(1)
                .organizationOutcome(new java.util.LinkedHashMap<>(Map.of(
                        "waiting", Map.of("kind", "DOCUMENT_PURPOSE"),
                        "purposeReview", Map.of("inputHash", "a".repeat(64), "kind", "RESOURCE_LINK",
                                "reasons", List.of("正文仅包含资源链接"), "decision", "INCLUDE"))))
                .build();
        assertThat(ResumeCredential.grant(purpose)).isTrue();
        var rows = new ArrayList<>(List.of(purpose));
        var executed = new ArrayList<UUID>();
        activateRemovingFrom(rows);
        doAnswer(call -> {
            executed.add(call.getArgument(0));
            return null;
        }).when(jobService).executeBookTask(any(), eq(runId));

        assertThat(handover.drain(runId)).isEqualTo(1);
        assertThat(executed).containsExactly(purpose.getId());
        assertThat(purpose.getStatus()).isEqualTo(PipelineTaskStatus.PENDING.name());
        assertThat(purpose.getScrapeStatus()).isEqualTo("PENDING");
        assertThat(purpose.getOrganizationOutcome()).doesNotContainKey("waiting").containsKey("purposeReview");
        assertThat(ResumeCredential.idOf(purpose)).isNull();
        assertThat(handover.drain(runId)).isZero();
    }

    // ── 夹具 ──────────────────────────────────────────────────────────────

    /** 队列预读时刻的行快照（同一 id、同一凭据）：用于模拟"预读到加锁之间行已变化"。 */
    private static PipelineTask staleSnapshotOf(PipelineTask task) {
        return PipelineTask.builder()
                .id(task.getId())
                .status(task.getStatus())
                .scrapeStatus(task.getScrapeStatus())
                .createdAt(task.getCreatedAt())
                .updatedAt(task.getUpdatedAt())
                .currentAttemptNo(task.getCurrentAttemptNo())
                .organizationOutcome(task.getOrganizationOutcome())
                .resumeRequest(task.getResumeRequest())
                .build();
    }

    /** 真实激活会执行回调（消费凭据）并把任务移出待裁决集合；这里如实模拟。 */
    @SuppressWarnings("unchecked")
    private void activateRemovingFrom(List<PipelineTask> rows) {
        when(taskRepository.findByRunIdAndStatusIn(runId, List.of(PipelineTaskStatus.PENDING_ARBITRATION.name())))
                .thenAnswer(call -> rows.stream()
                        .filter(row -> PipelineTaskStatus.PENDING_ARBITRATION.name().equals(row.getStatus()))
                        .toList());
        when(runService.activateRunForResume(any(), any())).thenAnswer(call -> {
            UUID taskId = call.getArgument(0);
            var row = rows.stream().filter(r -> r.getId().equals(taskId)).findFirst().orElseThrow();
            ((java.util.function.Consumer<PipelineTask>) call.getArgument(1)).accept(row);
            rows.remove(row);
            return PipelineRun.builder().id(runId).build();
        });
    }

    /** 停在"来源待裁决"、且用户已确认该来源的任务（真实裁决命令留下的行）。 */
    private static PipelineTask waiting(int minutes) {
        return waiting("SOURCE", minutes);
    }

    private static PipelineTask waiting(String kind, int minutes) {
        PipelineTask task = PipelineTask.builder()
                .id(UUID.randomUUID())
                .status(PipelineTaskStatus.PENDING_ARBITRATION.name())
                .scrapeStatus(ScrapeStatus.ARBITRATION_RESOLVED.name())
                .createdAt(LocalDateTime.of(2026, 11, 15, 20, minutes))
                .updatedAt(LocalDateTime.of(2026, 11, 15, 20, 0))
                .currentAttemptNo(1)
                .organizationOutcome(Map.of("waiting", Map.of("kind", kind)))
                .build();
        assertThat(ResumeCredential.grant(task)).isTrue();
        return task;
    }

    /** 停在"来源待裁决"、但用户还没决定的任务。 */
    private static PipelineTask awaitWithoutDecision(int minutes) {
        return PipelineTask.builder()
                .id(UUID.randomUUID())
                .status(PipelineTaskStatus.PENDING_ARBITRATION.name())
                .scrapeStatus(ScrapeStatus.MULTI_RESULT.name())
                .createdAt(LocalDateTime.of(2026, 11, 15, 20, minutes))
                .updatedAt(LocalDateTime.of(2026, 11, 15, 20, 0))
                .currentAttemptNo(1)
                .organizationOutcome(Map.of("waiting", Map.of("kind", "SOURCE")))
                .build();
    }
}
