package com.unifiedmedia.cms.pipeline.run;

import com.unifiedmedia.cms.entity.PipelineJob;
import com.unifiedmedia.cms.entity.PipelineRun;
import com.unifiedmedia.cms.entity.PipelineRunStatus;
import com.unifiedmedia.cms.entity.PipelineTask;
import com.unifiedmedia.cms.entity.PipelineTaskNodeLog;
import com.unifiedmedia.cms.entity.RunTriggerType;
import com.unifiedmedia.cms.pipeline.core.PipelineTaskStatus;
import com.unifiedmedia.cms.pipeline.spi.PipelineEventListener;
import com.unifiedmedia.cms.repository.PipelineJobRepository;
import com.unifiedmedia.cms.repository.PipelineRunRepository;
import com.unifiedmedia.cms.repository.PipelineTaskNodeLogRepository;
import com.unifiedmedia.cms.repository.PipelineTaskRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InOrder;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * DEV-06B.1 取消领域服务单元测试 — 覆盖规范第三节/第五节/第六节的 15 个定向场景：
 * 状态转换语义、时间/原因字段、Task/Attempt 选择性取消、幂等、终态拒绝、
 * 最新 Run 投影、事件只发布一次、锁顺序（Job → Run → Task/Attempt）。
 */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class PipelineRunCancellationServiceTest {

    @Mock private PipelineRunRepository runRepository;
    @Mock private PipelineJobRepository jobRepository;
    @Mock private PipelineTaskRepository taskRepository;
    @Mock private PipelineTaskNodeLogRepository nodeLogRepository;
    /** 仅用于构造真实 PipelineRunService（其 activateRun/failDispatchedTask 依赖），取消服务已不再注入 */
    @Mock private PipelineEventListener listener;

    private PipelineRunCancellationService service;

    private UUID jobId;
    private UUID runId;
    private PipelineJob job;

    @BeforeEach
    void setUp() {
        // 真实 PipelineRunService：取消服务委托其 syncJobCompatStatusFromCancellation，
        // 投影语义（latest-run guard / errorMessage 清空）必须在测试中真实生效
        PipelineRunService realRunService = new PipelineRunService(
                runRepository,
                jobRepository,
                taskRepository,
                List.of(),
                new com.unifiedmedia.cms.security.SensitiveConfigSanitizer(org.mockito.Mockito.mock(com.unifiedmedia.cms.plugin.PluginConfigurationSchemas.class)), new com.unifiedmedia.cms.plugin.PluginRuntimeGate());
        service = new PipelineRunCancellationService(runRepository, jobRepository, taskRepository,
                nodeLogRepository, realRunService, List.of(listener));
        jobId = UUID.randomUUID();
        runId = UUID.randomUUID();
        job = PipelineJob.builder().id(jobId).name("j").status(PipelineTaskStatus.RUNNING.name()).build();
        // ★ DEV-06B.1A：cancel() 预读只取 jobId 标量（不缓存 Run 实体），
        // 状态修改基于 lockById 返回的锁定行权威实体
        lenient().when(runRepository.findJobIdById(runId)).thenReturn(Optional.of(jobId));
        lenient().when(runRepository.lockJobForUpdate(jobId)).thenReturn(Optional.of(jobId));
        lenient().when(runRepository.lockById(runId)).thenReturn(Optional.of(
                PipelineRun.builder().id(runId).jobId(jobId).status(PipelineRunStatus.RUNNING).build()));
        lenient().when(jobRepository.findById(jobId)).thenReturn(Optional.of(job));
        lenient().when(runRepository.findFirstByJobIdOrderByCreatedAtDesc(jobId)).thenReturn(Optional.empty());
    }

    /** lockById 锁定行返回的权威 Run（决定实际转换分支） */
    private void lockedRunIs(PipelineRun run) {
        when(runRepository.lockById(runId)).thenReturn(Optional.of(run));
    }

    private PipelineTask task(String status) {
        return PipelineTask.builder().id(UUID.randomUUID()).jobId(jobId).runId(runId)
                .filePath("/a.txt").status(status).build();
    }

    private PipelineTaskNodeLog attempt(String status, LocalDateTime start) {
        return PipelineTaskNodeLog.builder().id(UUID.randomUUID()).taskId(UUID.randomUUID())
                .runId(runId).nodeId("node-a").nodeName("NodeA")
                .taskAttemptNo(1).nodeAttemptNo(1).sequenceNo(1)
                .triggerType("INITIAL").status(status).startTime(start).build();
    }

    // ==================== QUEUED → CANCELLED ====================

    @Nested
    @DisplayName("QUEUED → CANCELLED（同步取消）")
    class QueuedCancel {

        @Test
        @DisplayName("场景1：QUEUED Run 取消 — 状态/时间/原因正确，errorMessage 保持为空")
        void queuedCancelFields() {
            PipelineRun run = PipelineRun.builder().id(runId).jobId(jobId)
                    .status(PipelineRunStatus.QUEUED).build();
            lockedRunIs(run);
            // DEV-06B.2：Task 事件集合来源（默认空，事件专项在 EventSupplement 嵌套类覆盖）
            when(taskRepository.findByRunIdAndStatusIn(eq(runId), anyList()))
                    .thenReturn(List.of());

            PipelineRunCancellationService.CancellationResult result = service.cancel(runId, "不想跑了");

            assertThat(result.isTransitioned()).isTrue();
            assertThat(result.getStatus()).isEqualTo(PipelineRunStatus.CANCELLED);
            assertThat(result.getRunId()).isEqualTo(runId);
            assertThat(result.getJobId()).isEqualTo(jobId);
            assertThat(run.getStatus()).isEqualTo(PipelineRunStatus.CANCELLED);
            assertThat(run.getCancelRequestedAt()).isNotNull();
            assertThat(run.getFinishedAt()).isNotNull();
            assertThat(run.getStatusMessage()).isEqualTo("不想跑了");
            assertThat(run.getErrorMessage()).isNull(); // 取消不是错误
            assertThat(result.getFinishedAt()).isEqualTo(run.getFinishedAt());
            assertThat(result.getCancelRequestedAt()).isEqualTo(run.getCancelRequestedAt());
            assertThat(result.getMessage()).isEqualTo("不想跑了");
        }

        @Test
        @DisplayName("场景1b：空白原因回退为默认「用户请求取消」")
        void blankReasonDefaults() {
            PipelineRun run = PipelineRun.builder().id(runId).jobId(jobId)
                    .status(PipelineRunStatus.QUEUED).build();
            lockedRunIs(run);
            when(taskRepository.findByRunIdAndStatusIn(eq(runId), anyList()))
                    .thenReturn(List.of());

            PipelineRunCancellationService.CancellationResult result = service.cancel(runId, "   ");

            assertThat(run.getStatusMessage()).isEqualTo("用户请求取消");
            assertThat(result.getMessage()).isEqualTo("用户请求取消");
        }

        @Test
        @DisplayName("场景2：PENDING/QUEUED Task 被取消，RUNNING/SUCCESS/FAILED Task 不动")
        void selectiveTaskCancellation() {
            PipelineRun run = PipelineRun.builder().id(runId).jobId(jobId)
                    .status(PipelineRunStatus.QUEUED).build();
            lockedRunIs(run);
            when(taskRepository.cancelUnstartedByRunId(eq(runId), any())).thenReturn(2);
            when(taskRepository.findByRunIdAndStatusIn(eq(runId), anyList()))
                    .thenReturn(List.of(task("PENDING"), task("QUEUED"))); // 事件集合快照
            when(nodeLogRepository.findByRunIdAndStatusIn(eq(runId), anyList()))
                    .thenReturn(List.of(attempt("RUNNING", LocalDateTime.now().minusMinutes(1))));
            when(nodeLogRepository.cancelUnfinishedById(any(), any(), any(), any())).thenReturn(1);

            PipelineRunCancellationService.CancellationResult result = service.cancel(runId, null);

            // 条件更新只命中未启动 Task（PENDING/QUEUED）
            verify(taskRepository).cancelUnstartedByRunId(eq(runId), any());
            assertThat(result.getCancelledTaskCount()).isEqualTo(2);
            assertThat(result.getCancelledAttemptCount()).isEqualTo(1);
        }

        @Test
        @DisplayName("场景3：未完成 Attempt（PENDING/RUNNING）被置 CANCELLED，终态 Attempt 不触碰")
        void selectiveAttemptCancellation() {
            PipelineRun run = PipelineRun.builder().id(runId).jobId(jobId)
                    .status(PipelineRunStatus.QUEUED).build();
            lockedRunIs(run);
            when(taskRepository.cancelUnstartedByRunId(eq(runId), any())).thenReturn(0);
            LocalDateTime start = LocalDateTime.now().minusSeconds(30);
            PipelineTaskNodeLog running = attempt("RUNNING", start);
            PipelineTaskNodeLog pending = attempt("PENDING", null);
            when(nodeLogRepository.findByRunIdAndStatusIn(eq(runId), anyList()))
                    .thenReturn(List.of(running, pending));
            when(nodeLogRepository.cancelUnfinishedById(any(), any(), any(), any())).thenReturn(1);

            service.cancel(runId, "cancel");

            ArgumentCaptor<UUID> attemptCaptor = ArgumentCaptor.forClass(UUID.class);
            verify(nodeLogRepository, times(2)).cancelUnfinishedById(attemptCaptor.capture(),
                    any(), any(), any());
            assertThat(attemptCaptor.getAllValues()).containsExactlyInAnyOrder(
                    running.getId(), pending.getId());
            // durationMs 由 startTime 计算（PENDING 无 startTime → null 由仓储条件更新兜底）
            verify(nodeLogRepository).cancelUnfinishedById(eq(running.getId()), any(), eq(30_000L), any());
        }

        @Test
        @DisplayName("场景4：锁顺序 Job → Run（先 lockJobForUpdate 后 lockById）")
        void lockOrderJobThenRun() {
            PipelineRun run = PipelineRun.builder().id(runId).jobId(jobId)
                    .status(PipelineRunStatus.QUEUED).build();
            lockedRunIs(run);
            when(taskRepository.findByRunIdAndStatusIn(eq(runId), anyList()))
                    .thenReturn(List.of());

            service.cancel(runId, "x");

            InOrder order = inOrder(runRepository);
            order.verify(runRepository).findJobIdById(runId);     // 预读定位 Job（无锁标量，不缓存实体）
            order.verify(runRepository).lockJobForUpdate(jobId);  // Job 行锁
            order.verify(runRepository).lockById(runId);          // Run 行锁（返回权威实体）
        }

        @Test
        @DisplayName("场景6：QUEUED→CANCELLED 同步发布一次 runStatusChanged（无重复）")
        void singleEventPublished() {
            PipelineRun run = PipelineRun.builder().id(runId).jobId(jobId)
                    .status(PipelineRunStatus.QUEUED).build();
            lockedRunIs(run);
            when(taskRepository.findByRunIdAndStatusIn(eq(runId), anyList()))
                    .thenReturn(List.of());

            service.cancel(runId, "x");

            verify(listener, times(1)).onRunStatusChanged(eq(runId), eq(jobId),
                    eq(PipelineRunStatus.CANCELLED.name()), any());
        }

        @Test
        @DisplayName("场景7：QUEUED→CANCELLED 同步 Job 兼容投影为 CANCELLED 且 Job.errorMessage 清空")
        void jobProjectionCancelledClearsError() {
            PipelineRun run = PipelineRun.builder().id(runId).jobId(jobId)
                    .status(PipelineRunStatus.QUEUED).build();
            lockedRunIs(run);
            when(taskRepository.findByRunIdAndStatusIn(eq(runId), anyList()))
                    .thenReturn(List.of());
            job.setErrorMessage("旧失败信息");
            when(runRepository.findFirstByJobIdOrderByCreatedAtDesc(jobId)).thenReturn(Optional.of(run));

            service.cancel(runId, "x");

            assertThat(job.getStatus()).isEqualTo(PipelineRunStatus.CANCELLED.name());
            assertThat(job.getErrorMessage()).isNull(); // CANCELLED 非错误 → 清空
        }
    }

    // ==================== RUNNING → CANCELLING ====================

    @Nested
    @DisplayName("RUNNING → CANCELLING")
    class RunningCancel {

        @Test
        @DisplayName("场景5：RUNNING Run 取消 — 进入 CANCELLING，不触碰 Task/Attempt，finishedAt 为空")
        void runningEnterCancelling() {
            PipelineRun run = PipelineRun.builder().id(runId).jobId(jobId)
                    .status(PipelineRunStatus.RUNNING).build();
            lockedRunIs(run);

            PipelineRunCancellationService.CancellationResult result = service.cancel(runId, "停一下");

            assertThat(result.isTransitioned()).isTrue();
            assertThat(result.getStatus()).isEqualTo(PipelineRunStatus.CANCELLING);
            assertThat(run.getStatus()).isEqualTo(PipelineRunStatus.CANCELLING);
            assertThat(run.getCancelRequestedAt()).isNotNull();
            assertThat(run.getFinishedAt()).isNull();
            assertThat(run.getStatusMessage()).isEqualTo("停一下");
            assertThat(run.getErrorMessage()).isNull();
            // 不做 Task/Attempt 修改（DEV-06C 检查点负责）
            verify(taskRepository, never()).cancelUnstartedByRunId(any(), any());
            verify(taskRepository, never()).findByRunIdAndStatusIn(any(), anyList());
            verify(nodeLogRepository, never()).findByRunIdAndStatusIn(any(), anyList());
            verify(nodeLogRepository, never()).cancelUnfinishedById(any(), any(), any(), any());
        }

        @Test
        @DisplayName("场景5b：RUNNING→CANCELLING 发布一次 CANCELLING 事件；Job 投影保持 RUNNING")
        void cancellingProjectionStaysRunning() {
            PipelineRun run = PipelineRun.builder().id(runId).jobId(jobId)
                    .status(PipelineRunStatus.RUNNING).build();
            lockedRunIs(run);
            job.setStatus(PipelineTaskStatus.RUNNING.name());
            when(runRepository.findFirstByJobIdOrderByCreatedAtDesc(jobId)).thenReturn(Optional.of(run));

            service.cancel(runId, "x");

            verify(listener, times(1)).onRunStatusChanged(eq(runId), eq(jobId),
                    eq(PipelineRunStatus.CANCELLING.name()), any());
            // CANCELLING → RUNNING 投影，投影值未变 → 不保存 Job、不发 onJobStatusChanged
            assertThat(job.getStatus()).isEqualTo(PipelineTaskStatus.RUNNING.name());
        }
    }

    // ==================== 幂等 ====================

    @Nested
    @DisplayName("幂等重复取消")
    class Idempotency {

        @Test
        @DisplayName("场景8：CANCELLING 重复取消 — 幂等成功，不改首取消时间/原因，不发事件")
        void cancellingIdempotent() {
            LocalDateTime firstCancel = LocalDateTime.of(2026, 9, 9, 10, 0);
            PipelineRun run = PipelineRun.builder().id(runId).jobId(jobId)
                    .status(PipelineRunStatus.CANCELLING)
                    .cancelRequestedAt(firstCancel)
                    .statusMessage("第一次原因")
                    .build();
            lockedRunIs(run);

            PipelineRunCancellationService.CancellationResult result = service.cancel(runId, "第二次原因");

            assertThat(result.isTransitioned()).isFalse();
            assertThat(result.getStatus()).isEqualTo(PipelineRunStatus.CANCELLING);
            assertThat(result.getMessage()).isEqualTo("第一次原因"); // 保留首次原因
            assertThat(run.getCancelRequestedAt()).isEqualTo(firstCancel); // 不覆盖
            assertThat(run.getStatusMessage()).isEqualTo("第一次原因");
            verify(runRepository, never()).save(any()); // 不落库
            verify(listener, never()).onRunStatusChanged(any(), any(), any(), any());
        }

        @Test
        @DisplayName("场景9：CANCELLED 重复取消 — 幂等成功，finishedAt/cancelRequestedAt/事件均不变")
        void cancelledIdempotent() {
            LocalDateTime finished = LocalDateTime.of(2026, 9, 9, 10, 5);
            PipelineRun run = PipelineRun.builder().id(runId).jobId(jobId)
                    .status(PipelineRunStatus.CANCELLED)
                    .cancelRequestedAt(LocalDateTime.of(2026, 9, 9, 10, 0))
                    .finishedAt(finished)
                    .statusMessage("首次取消")
                    .build();
            lockedRunIs(run);

            PipelineRunCancellationService.CancellationResult result = service.cancel(runId, "再次");

            assertThat(result.isTransitioned()).isFalse();
            assertThat(result.getStatus()).isEqualTo(PipelineRunStatus.CANCELLED);
            assertThat(result.getFinishedAt()).isEqualTo(finished);
            assertThat(run.getFinishedAt()).isEqualTo(finished);
            assertThat(run.getCancelRequestedAt()).isEqualTo(LocalDateTime.of(2026, 9, 9, 10, 0));
            verify(runRepository, never()).save(any());
            verify(listener, never()).onRunStatusChanged(any(), any(), any(), any());
            verify(taskRepository, never()).cancelUnstartedByRunId(any(), any());
        }
    }

    // ==================== 终态拒绝 ====================

    @Nested
    @DisplayName("终态拒绝（无副作用）")
    class TerminalRejection {

        @Test
        @DisplayName("场景10：SUCCESS/FAILED/SKIPPED 拒绝取消（RUN_NOT_CANCELLABLE 语义；"
                + "PENDING_ARBITRATION 自 PLUGIN-01C.2 起可取消，由仲裁取消分支覆盖）")
        void terminalStatesRejected() {
            for (PipelineRunStatus terminal : List.of(PipelineRunStatus.SUCCESS,
                    PipelineRunStatus.FAILED, PipelineRunStatus.SKIPPED)) {
                PipelineRun run = PipelineRun.builder().id(runId).jobId(jobId)
                        .status(terminal).build();
                lockedRunIs(run);

                assertThatThrownBy(() -> service.cancel(runId, "x"))
                        .isInstanceOf(RunCancellationRejectedException.class)
                        .hasMessageContaining(terminal.name());
                // 无任何副作用
                verify(runRepository, never()).save(any());
                verify(listener, never()).onRunStatusChanged(any(), any(), any(), any());
            }
        }

        @Test
        @DisplayName("场景10b：Run 不存在抛 RunNotFoundException（RUN_NOT_FOUND 语义）")
        void missingRunRejected() {
            UUID missing = UUID.randomUUID();
            when(runRepository.findJobIdById(missing)).thenReturn(Optional.empty());

            assertThatThrownBy(() -> service.cancel(missing, "x"))
                    .isInstanceOf(RunNotFoundException.class);
        }

        @Test
        @DisplayName("场景10c：锁定行实体归属其他 Job → RunNotFoundException（不修改状态）")
        void ownershipMismatchRejected() {
            PipelineRun run = PipelineRun.builder().id(runId).jobId(UUID.randomUUID()) // 归属其他 Job
                    .status(PipelineRunStatus.QUEUED).build();
            when(runRepository.lockById(runId)).thenReturn(Optional.of(run));

            assertThatThrownBy(() -> service.cancel(runId, "x"))
                    .isInstanceOf(RunNotFoundException.class);
            verify(runRepository, never()).save(any());
        }
    }

    // ==================== 投影与事件（最新 Run 语义） ====================

    @Nested
    @DisplayName("最新 Run 投影")
    class Projection {

        @Test
        @DisplayName("场景15：非最新 Run 取消 — 不覆盖 Job 兼容投影（latest-run guard）")
        void staleRunDoesNotOverrideProjection() {
            PipelineRun run = PipelineRun.builder().id(runId).jobId(jobId)
                    .status(PipelineRunStatus.QUEUED).build();
            lockedRunIs(run);
            when(taskRepository.findByRunIdAndStatusIn(eq(runId), anyList()))
                    .thenReturn(List.of());
            PipelineRun newer = PipelineRun.builder().id(UUID.randomUUID()).jobId(jobId)
                    .status(PipelineRunStatus.RUNNING).build();
            when(runRepository.findFirstByJobIdOrderByCreatedAtDesc(jobId)).thenReturn(Optional.of(newer));
            job.setStatus(PipelineTaskStatus.RUNNING.name());

            service.cancel(runId, "x");

            // Job 投影不被旧 Run 的 CANCELLED 覆盖
            assertThat(job.getStatus()).isEqualTo(PipelineTaskStatus.RUNNING.name());
            verify(jobRepository, never()).save(any());
        }
    }

    // ==================== 执行权领取（QUEUED 启动竞态保护） ====================

    @Nested
    @DisplayName("claimForExecution（QUEUED 启动竞态保护）")
    class ExecutionClaim {

        private PipelineRunService newRunService() {
            return new PipelineRunService(runRepository, jobRepository, taskRepository,
                    List.of(),
                    new com.unifiedmedia.cms.security.SensitiveConfigSanitizer(org.mockito.Mockito.mock(com.unifiedmedia.cms.plugin.PluginConfigurationSchemas.class)), new com.unifiedmedia.cms.plugin.PluginRuntimeGate());
        }

        @Test
        @DisplayName("场景11：迟到的 worker 无法复活已取消的 QUEUED Run — 领取失败，不写 RUNNING")
        void lateWorkerCannotResurrectCancelledRun() {
            PipelineRunService rs = newRunService();
            // 条件更新不命中（Run 已被取消为 CANCELLED）
            when(runRepository.findById(runId)).thenReturn(Optional.of(
                    PipelineRun.builder().id(runId).jobId(jobId).status(PipelineRunStatus.CANCELLED).build()));
            when(runRepository.claimForExecution(eq(runId), any(), any())).thenReturn(0);

            PipelineRunService.RunExecutionClaim claim = rs.claimForExecution(runId);

            assertThat(claim.claimed()).isFalse();
            assertThat(claim.run()).isNull();
            assertThat(claim.jobId()).isNull();
            verify(runRepository, never()).save(any()); // 无陈旧实体覆盖
            verify(listener, never()).onRunStatusChanged(any(), any(), any(), any());
        }

        @Test
        @DisplayName("场景12：claim-then-cancel — 领取成功后取消请求使 Run 进入 CANCELLING")
        void claimThenCancelEntersCancelling() {
            PipelineRunService rs = newRunService();
            PipelineRun queued = PipelineRun.builder().id(runId).jobId(jobId)
                    .status(PipelineRunStatus.QUEUED).build();
            when(runRepository.findById(runId))
                    .thenReturn(Optional.of(queued))                        // 领取前读到 QUEUED
                    .thenReturn(Optional.of(runningAfterClaim()));          // ★ 领取后重读：数据库中的权威 RUNNING 实体
            when(runRepository.claimForExecution(eq(runId), any(), any())).thenReturn(1);

            PipelineRunService.RunExecutionClaim claim = rs.claimForExecution(runId);
            assertThat(claim.claimed()).isTrue();
            assertThat(claim.freshlyClaimed()).isTrue();
            // ★ DEV-06B.1A：返回对象必须是数据库更新后的权威状态，不允许假装"数据库已更新"
            assertThat(claim.run().getStatus()).isEqualTo(PipelineRunStatus.RUNNING);
            assertThat(claim.run().getStartedAt()).isNotNull();

            // 取消服务对已 RUNNING 的 Run 请求取消 → CANCELLING
            // ★ DEV-06B.1A：预读只取 jobId 标量，状态修改基于 lockById 返回的权威 RUNNING 实体
            PipelineRunCancellationService cs = new PipelineRunCancellationService(runRepository,
                    jobRepository, taskRepository, nodeLogRepository, rs, List.of());
            PipelineRun running = runningAfterClaim();
            when(runRepository.findJobIdById(runId)).thenReturn(Optional.of(jobId));
            when(runRepository.lockById(runId)).thenReturn(Optional.of(running));

            var result = cs.cancel(runId, "领取后取消");
            assertThat(result.getStatus()).isEqualTo(PipelineRunStatus.CANCELLING);
            assertThat(result.isTransitioned()).isTrue();
        }

        /** 领取成功后数据库中的权威实体：RUNNING + startedAt（模拟 clearAutomatically 后的重读） */
        private PipelineRun runningAfterClaim() {
            return PipelineRun.builder().id(runId).jobId(jobId)
                    .status(PipelineRunStatus.RUNNING)
                    .startedAt(LocalDateTime.now())
                    .build();
        }

        @Test
        @DisplayName("场景13：RUNNING Run 重入领取 — 合法 continue/重入不被误拒（freshlyClaimed=false）")
        void runningReentryAllowed() {
            PipelineRunService rs = newRunService();
            PipelineRun running = PipelineRun.builder().id(runId).jobId(jobId)
                    .status(PipelineRunStatus.RUNNING)
                    .startedAt(LocalDateTime.now().minusMinutes(5)).build();
            when(runRepository.findById(runId)).thenReturn(Optional.of(running));
            when(runRepository.claimForExecution(eq(runId), any(), any())).thenReturn(1);

            PipelineRunService.RunExecutionClaim claim = rs.claimForExecution(runId);

            assertThat(claim.claimed()).isTrue();
            assertThat(claim.freshlyClaimed()).isFalse(); // 不覆盖 startedAt、不发重复事件
            // ★ DEV-06B.1A：重入返回权威实体，startedAt 保持原值不被覆盖
            assertThat(claim.run().getStatus()).isEqualTo(PipelineRunStatus.RUNNING);
            assertThat(claim.run().getStartedAt()).isEqualTo(running.getStartedAt());
        }

        @Test
        @DisplayName("场景14：CANCELLING Run — worker 领取失败，静默退出（不标 FAILED、不做节点工作）")
        void cancellingRunWorkerExits() {
            PipelineRunService rs = newRunService();
            when(runRepository.findById(runId)).thenReturn(Optional.of(
                    PipelineRun.builder().id(runId).jobId(jobId).status(PipelineRunStatus.CANCELLING).build()));
            when(runRepository.claimForExecution(eq(runId), any(), any())).thenReturn(0);

            PipelineRunService.RunExecutionClaim claim = rs.claimForExecution(runId);

            assertThat(claim.claimed()).isFalse();
            verify(runRepository, never()).save(any());
            // worker 侧（PipelineJobService.executeRun）对未领取结果直接 return：
            // 不调用 markRunFailed / finalizeRun / 图解析 / 扫描 —— 该语义由
            // PipelineJobServiceTest 覆盖（executeRun 分支），此处锁定领取层契约。
        }

        @Test
        @DisplayName("场景14b：领取条件更新只允许 QUEUED/RUNNING — 终态（SUCCESS/FAILED）不可重入")
        void terminalRunsNotClaimable() {
            PipelineRunService rs = newRunService();
            for (PipelineRunStatus terminal : List.of(PipelineRunStatus.SUCCESS, PipelineRunStatus.FAILED)) {
                when(runRepository.findById(runId)).thenReturn(Optional.of(
                        PipelineRun.builder().id(runId).jobId(jobId).status(terminal).build()));
                when(runRepository.claimForExecution(eq(runId), any(), any())).thenReturn(0);

                PipelineRunService.RunExecutionClaim claim = rs.claimForExecution(runId);
                assertThat(claim.claimed()).isFalse();
            }
        }

        @Test
        @DisplayName("场景11b：QUEUED 领取成功 — 原子提升 RUNNING，startedAt 填写，实体来自领取事务")
        void queuedClaimFresh() {
            PipelineRunService rs = newRunService();
            PipelineRun queued = PipelineRun.builder().id(runId).jobId(jobId)
                    .status(PipelineRunStatus.QUEUED).build();
            when(runRepository.findById(runId))
                    .thenReturn(Optional.of(queued))
                    .thenReturn(Optional.of(runningAfterClaim())); // 领取后重读：权威 RUNNING 实体
            when(runRepository.claimForExecution(eq(runId), any(), any())).thenReturn(1);

            PipelineRunService.RunExecutionClaim claim = rs.claimForExecution(runId);

            assertThat(claim.claimed()).isTrue();
            assertThat(claim.freshlyClaimed()).isTrue();
            assertThat(claim.jobId()).isEqualTo(jobId);
            // ★ DEV-06B.1A：返回对象必须是数据库更新后的权威状态
            assertThat(claim.run().getStatus()).isEqualTo(PipelineRunStatus.RUNNING);
            assertThat(claim.run().getStartedAt()).isNotNull();
        }
    }

    // ==================== DEV-06B.2：Task / NodeAttempt 取消事件补齐 ====================

    @Nested
    @DisplayName("DEV-06B.2 Task / NodeAttempt 取消事件")
    class EventSupplement {

        @Test
        @DisplayName("事件1：两个 Task 实际取消 → 精确发布两个 Task CANCELLED 事件（errorMessage 为空）")
        void twoCancelledTasksPublishTwoEvents() {
            PipelineRun run = PipelineRun.builder().id(runId).jobId(jobId)
                    .status(PipelineRunStatus.QUEUED).build();
            lockedRunIs(run);
            PipelineTask t1 = task("PENDING");
            PipelineTask t2 = task("QUEUED");
            when(taskRepository.findByRunIdAndStatusIn(eq(runId), anyList()))
                    .thenReturn(List.of(t1, t2));
            when(taskRepository.cancelUnstartedByRunId(eq(runId), any())).thenReturn(2);

            service.cancel(runId, "取消整个运行");

            ArgumentCaptor<UUID> taskCaptor = ArgumentCaptor.forClass(UUID.class);
            ArgumentCaptor<String> statusCaptor = ArgumentCaptor.forClass(String.class);
            ArgumentCaptor<String> errorCaptor = ArgumentCaptor.forClass(String.class);
            verify(listener, times(2)).onTaskStatusChanged(taskCaptor.capture(),
                    eq(jobId), statusCaptor.capture(), errorCaptor.capture());
            assertThat(taskCaptor.getAllValues()).containsExactlyInAnyOrder(t1.getId(), t2.getId());
            assertThat(statusCaptor.getAllValues()).containsExactly("CANCELLED", "CANCELLED");
            // 取消不是失败 → errorMessage 必须为空（不含取消原因）
            assertThat(errorCaptor.getAllValues()).containsExactly(null, null);
        }

        @Test
        @DisplayName("事件2：已终态 Task 不在快照中 → 不发布 Task 事件")
        void terminalTasksNoEvent() {
            PipelineRun run = PipelineRun.builder().id(runId).jobId(jobId)
                    .status(PipelineRunStatus.QUEUED).build();
            lockedRunIs(run);
            // 快照查询只返回 PENDING/QUEUED —— 终态 Task 不会出现在事件集合中
            when(taskRepository.findByRunIdAndStatusIn(eq(runId), anyList()))
                    .thenReturn(List.of(task("PENDING")));

            service.cancel(runId, "x");

            verify(listener, times(1)).onTaskStatusChanged(any(), eq(jobId),
                    eq("CANCELLED"), any());
        }

        @Test
        @DisplayName("事件3：一个 Attempt 实际取消 → 发布同 attemptId 的 finished(CANCELLED)，18 字段完整")
        void oneCancelledAttemptPublishesFinishedEvent() {
            PipelineRun run = PipelineRun.builder().id(runId).jobId(jobId)
                    .status(PipelineRunStatus.QUEUED).build();
            lockedRunIs(run);
            LocalDateTime start = LocalDateTime.now().minusSeconds(10);
            PipelineTaskNodeLog running = PipelineTaskNodeLog.builder()
                    .id(UUID.randomUUID()).taskId(UUID.randomUUID()).runId(runId)
                    .nodeId("node-a").nodeName("ArchiveNode").nodeLabel("归档写入")
                    .taskAttemptNo(2).nodeAttemptNo(3).sequenceNo(4)
                    .triggerType("TASK_RETRY").status("RUNNING")
                    .startTime(start)
                    .scrapeStatus("SINGLE_RESULT").logOutput("历史日志")
                    .errorMessage(null) // 取消不写错误
                    .build();
            when(nodeLogRepository.findByRunIdAndStatusIn(eq(runId), anyList()))
                    .thenReturn(List.of(running));
            when(nodeLogRepository.cancelUnfinishedById(eq(running.getId()), any(), any(), any()))
                    .thenReturn(1);
            when(taskRepository.findByRunIdAndStatusIn(eq(runId), anyList()))
                    .thenReturn(List.of());

            service.cancel(runId, "取消");

            var eventCaptor = ArgumentCaptor.forClass(
                    com.unifiedmedia.cms.pipeline.payload.NodeAttemptEvent.class);
            verify(listener, times(1)).onNodeAttemptFinished(eventCaptor.capture());
            var e = eventCaptor.getValue();
            // 18 字段完整性（started 与 finished 同 attemptId）
            assertThat(e.attemptId()).isEqualTo(running.getId());
            assertThat(e.runId()).isEqualTo(runId);
            assertThat(e.taskId()).isEqualTo(running.getTaskId());
            assertThat(e.jobId()).isEqualTo(jobId);
            assertThat(e.taskAttemptNo()).isEqualTo(2);
            assertThat(e.nodeId()).isEqualTo("node-a");
            assertThat(e.nodeName()).isEqualTo("ArchiveNode");
            assertThat(e.nodeLabel()).isEqualTo("归档写入");
            assertThat(e.nodeAttemptNo()).isEqualTo(3);
            assertThat(e.sequenceNo()).isEqualTo(4);
            assertThat(e.triggerType()).isEqualTo("TASK_RETRY");
            assertThat(e.status()).isEqualTo("CANCELLED");
            assertThat(e.startTime()).isEqualTo(start.toString());
            assertThat(e.endTime()).isNotNull(); // 取消时刻（与数据库一致）
            assertThat(e.durationMs()).isNotNull();
            assertThat(e.errorMessage()).isNull(); // 保留原值（null）—— 不把取消原因写成错误
            assertThat(e.scrapeStatus()).isEqualTo("SINGLE_RESULT");
            assertThat(e.logOutput()).isEqualTo("历史日志");
            // 归属正确：runId/taskId/jobId 均来自本 Run
            assertThat(e.status()).isEqualTo("CANCELLED");
        }

        @Test
        @DisplayName("事件4：Attempt 事件 18 字段均被映射（无字段遗漏漂移）— 与实体一一对应")
        void attemptEventFieldMappingComplete() {
            PipelineRun run = PipelineRun.builder().id(runId).jobId(jobId)
                    .status(PipelineRunStatus.QUEUED).build();
            lockedRunIs(run);
            LocalDateTime start = LocalDateTime.of(2026, 9, 9, 1, 0, 0);
            LocalDateTime end = LocalDateTime.of(2026, 9, 9, 1, 0, 5);
            PipelineTaskNodeLog a = PipelineTaskNodeLog.builder()
                    .id(UUID.randomUUID()).taskId(UUID.randomUUID()).runId(runId)
                    .nodeId("n1").nodeName("NN").nodeLabel("NL")
                    .taskAttemptNo(1).nodeAttemptNo(2).sequenceNo(3)
                    .triggerType("INITIAL").status("PENDING")
                    .startTime(start).endTime(end).durationMs(5_000L)
                    .errorMessage("e").scrapeStatus("NO_DATA").logOutput("log")
                    .build();
            when(nodeLogRepository.findByRunIdAndStatusIn(eq(runId), anyList()))
                    .thenReturn(List.of(a));
            when(nodeLogRepository.cancelUnfinishedById(any(), any(), any(), any()))
                    .thenReturn(1);
            when(taskRepository.findByRunIdAndStatusIn(eq(runId), anyList()))
                    .thenReturn(List.of());

            service.cancel(runId, "x");

            ArgumentCaptor<LocalDateTime> endTimeCaptor = ArgumentCaptor.forClass(LocalDateTime.class);
            ArgumentCaptor<Long> durationCaptor = ArgumentCaptor.forClass(Long.class);
            verify(nodeLogRepository).cancelUnfinishedById(eq(a.getId()), endTimeCaptor.capture(),
                    durationCaptor.capture(), any());

            var eventCaptor = ArgumentCaptor.forClass(
                    com.unifiedmedia.cms.pipeline.payload.NodeAttemptEvent.class);
            verify(listener).onNodeAttemptFinished(eventCaptor.capture());
            var e = eventCaptor.getValue();
            // NodeAttemptEvent record 恰有 18 个字段，逐字段核对（attemptId/runId/taskId/jobId/
            // taskAttemptNo/nodeId/nodeName/nodeLabel/nodeAttemptNo/sequenceNo/triggerType/
            // status/startTime/endTime/durationMs/errorMessage/scrapeStatus/logOutput）
            assertThat(e.attemptId()).isEqualTo(a.getId());
            assertThat(e.runId()).isEqualTo(runId);
            assertThat(e.taskId()).isEqualTo(a.getTaskId());
            assertThat(e.jobId()).isEqualTo(jobId);
            assertThat(e.taskAttemptNo()).isEqualTo(1);
            assertThat(e.nodeId()).isEqualTo("n1");
            assertThat(e.nodeName()).isEqualTo("NN");
            assertThat(e.nodeLabel()).isEqualTo("NL");
            assertThat(e.nodeAttemptNo()).isEqualTo(2);
            assertThat(e.sequenceNo()).isEqualTo(3);
            assertThat(e.triggerType()).isEqualTo("INITIAL");
            assertThat(e.status()).isEqualTo("CANCELLED");   // 覆盖为条件更新写入值
            assertThat(e.startTime()).isEqualTo(start.toString()); // 实体原值
            // endTime/durationMs 与数据库取消写入值一致：endTime=取消时刻、
            // durationMs=Duration.between(startTime, 取消时刻)
            assertThat(e.endTime()).isEqualTo(endTimeCaptor.getValue().toString());
            assertThat(e.durationMs()).isEqualTo(durationCaptor.getValue());
            assertThat(e.endTime()).isNotEqualTo(end.toString()); // 不用实体更新前的旧 endTime
            assertThat(e.errorMessage()).isEqualTo("e");      // 原值保留（COALESCE 语义）
            assertThat(e.scrapeStatus()).isEqualTo("NO_DATA");
            assertThat(e.logOutput()).isEqualTo("log");
        }

        @Test
        @DisplayName("事件5：条件更新返回 0（已被并发终结）→ 不发 Attempt 事件，不计入数量")
        void conditionalUpdateMissNoEvent() {
            PipelineRun run = PipelineRun.builder().id(runId).jobId(jobId)
                    .status(PipelineRunStatus.QUEUED).build();
            lockedRunIs(run);
            PipelineTaskNodeLog stale = attempt("RUNNING", LocalDateTime.now().minusMinutes(1));
            when(nodeLogRepository.findByRunIdAndStatusIn(eq(runId), anyList()))
                    .thenReturn(List.of(stale));
            when(nodeLogRepository.cancelUnfinishedById(eq(stale.getId()), any(), any(), any()))
                    .thenReturn(0); // 已被并发终结
            when(taskRepository.findByRunIdAndStatusIn(eq(runId), anyList()))
                    .thenReturn(List.of());

            var result = service.cancel(runId, "x");

            verify(listener, never()).onNodeAttemptFinished(any());
            assertThat(result.getCancelledAttemptCount()).isEqualTo(0);
        }

        @Test
        @DisplayName("事件6：RUNNING → CANCELLING 不发 Task/Attempt 事件，只发一次 Run CANCELLING")
        void cancellingOnlyRunEvent() {
            PipelineRun run = PipelineRun.builder().id(runId).jobId(jobId)
                    .status(PipelineRunStatus.RUNNING).build();
            lockedRunIs(run);

            service.cancel(runId, "x");

            verify(listener, never()).onTaskStatusChanged(any(), any(), any(), any());
            verify(listener, never()).onNodeAttemptFinished(any());
            verify(listener, times(1)).onRunStatusChanged(eq(runId), eq(jobId),
                    eq("CANCELLING"), any());
        }

        @Test
        @DisplayName("事件7：CANCELLING/CANCELLED 幂等取消不重复发任何事件")
        void idempotentNoEvents() {
            LocalDateTime firstCancel = LocalDateTime.of(2026, 9, 9, 10, 0);
            PipelineRun cancelling = PipelineRun.builder().id(runId).jobId(jobId)
                    .status(PipelineRunStatus.CANCELLING)
                    .cancelRequestedAt(firstCancel).statusMessage("第一次原因").build();
            lockedRunIs(cancelling);
            service.cancel(runId, "第二次原因");
            verify(listener, never()).onRunStatusChanged(any(), any(), any(), any());
            verify(listener, never()).onTaskStatusChanged(any(), any(), any(), any());
            verify(listener, never()).onNodeAttemptFinished(any());

            // CANCELLED 幂等
            PipelineRun cancelled = PipelineRun.builder().id(runId).jobId(jobId)
                    .status(PipelineRunStatus.CANCELLED)
                    .cancelRequestedAt(firstCancel)
                    .finishedAt(firstCancel.plusMinutes(5))
                    .statusMessage("首次取消").build();
            lockedRunIs(cancelled);
            service.cancel(runId, "再次");
            verify(listener, never()).onRunStatusChanged(any(), any(), any(), any());
            verify(listener, never()).onTaskStatusChanged(any(), any(), any(), any());
            verify(listener, never()).onNodeAttemptFinished(any());
        }

        @Test
        @DisplayName("事件8：事件顺序 — Attempt finished → Task statusChanged → Run statusChanged")
        void eventOrderAttemptThenTaskThenRun() {
            PipelineRun run = PipelineRun.builder().id(runId).jobId(jobId)
                    .status(PipelineRunStatus.QUEUED).build();
            lockedRunIs(run);
            PipelineTaskNodeLog a = attempt("RUNNING", LocalDateTime.now().minusSeconds(5));
            when(nodeLogRepository.findByRunIdAndStatusIn(eq(runId), anyList()))
                    .thenReturn(List.of(a));
            when(nodeLogRepository.cancelUnfinishedById(eq(a.getId()), any(), any(), any()))
                    .thenReturn(1);
            when(taskRepository.findByRunIdAndStatusIn(eq(runId), anyList()))
                    .thenReturn(List.of(task("PENDING")));

            service.cancel(runId, "x");

            InOrder order = inOrder(listener);
            order.verify(listener).onNodeAttemptFinished(any());       // 1. Attempt
            order.verify(listener).onTaskStatusChanged(any(), eq(jobId),
                    eq("CANCELLED"), any());                            // 2. Task
            order.verify(listener).onRunStatusChanged(eq(runId), eq(jobId),
                    eq("CANCELLED"), any());                            // 3. Run
        }

        @Test
        @DisplayName("事件9：事件 errorMessage 不含取消原因（Run 事件恒为 null）")
        void runEventErrorNull() {
            PipelineRun run = PipelineRun.builder().id(runId).jobId(jobId)
                    .status(PipelineRunStatus.QUEUED).build();
            lockedRunIs(run);
            when(taskRepository.findByRunIdAndStatusIn(eq(runId), anyList()))
                    .thenReturn(List.of());

            service.cancel(runId, "我的取消原因abc");

            verify(listener, times(1)).onRunStatusChanged(eq(runId), eq(jobId),
                    eq("CANCELLED"), eq(null)); // errorMessage 恒为 null，不夹带 reason
        }

        @Test
        @DisplayName("事件10：发布事件时数据库目标状态已是 CANCELLED（Run 先落库再发事件）")
        void eventsPublishedAfterRunSaved() {
            PipelineRun run = PipelineRun.builder().id(runId).jobId(jobId)
                    .status(PipelineRunStatus.QUEUED).build();
            lockedRunIs(run);
            when(taskRepository.findByRunIdAndStatusIn(eq(runId), anyList()))
                    .thenReturn(List.of());

            service.cancel(runId, "x");

            // save(run) 先于事件发布：事件回调时实体状态已是 CANCELLED
            InOrder order = inOrder(runRepository, listener);
            order.verify(runRepository).save(run);
            order.verify(listener).onRunStatusChanged(eq(runId), eq(jobId),
                    eq("CANCELLED"), any());
        }
    }

    // ==================== DEV-06C.1：取消收敛 tryCompleteCancellation ====================

    @Nested
    @DisplayName("DEV-06C.1 统一取消收敛")
    class Convergence {

        private void convergingRunIs(PipelineRunStatus status) {
            lockedRunIs(PipelineRun.builder().id(runId).jobId(jobId)
                    .status(status).cancelRequestedAt(LocalDateTime.now().minusMinutes(1))
                    .statusMessage("用户请求取消").build());
        }

        @Test
        @DisplayName("收敛1：CANCELLING 且无任何 Task → 直接 CANCELLED")
        void cancellingNoTasksConverges() {
            convergingRunIs(PipelineRunStatus.CANCELLING);
            when(taskRepository.findByRunIdAndStatusIn(eq(runId), anyList())).thenReturn(List.of());
            when(nodeLogRepository.findByRunIdAndStatusIn(eq(runId), anyList())).thenReturn(List.of());
            when(taskRepository.existsByRunIdAndStatus(runId, "RUNNING")).thenReturn(false);
            when(nodeLogRepository.existsByRunIdAndStatus(runId, "RUNNING")).thenReturn(false);

            var completion = service.tryCompleteCancellation(runId);

            assertThat(completion.isTouched()).isTrue();
            assertThat(completion.isCompleted()).isTrue();
            assertThat(completion.getStatus()).isEqualTo(PipelineRunStatus.CANCELLED);
            verify(runRepository).save(argThat(r -> r != null
                    && r.getStatus() == PipelineRunStatus.CANCELLED
                    && r.getFinishedAt() != null
                    && r.getErrorMessage() == null
                    && r.getCancelRequestedAt() != null
                    && "用户请求取消".equals(r.getStatusMessage())));
            verify(listener).onRunStatusChanged(eq(runId), eq(jobId), eq("CANCELLED"), isNull());
        }

        @Test
        @DisplayName("收敛2：CANCELLING 只有终态 Task（SUCCESS/FAILED）→ 无活动子项，CANCELLED")
        void cancellingOnlyTerminalTasksConverges() {
            convergingRunIs(PipelineRunStatus.CANCELLING);
            when(taskRepository.findByRunIdAndStatusIn(eq(runId), anyList()))
                    .thenReturn(List.of()); // 终态 Task 不在未启动快照中
            when(nodeLogRepository.findByRunIdAndStatusIn(eq(runId), anyList())).thenReturn(List.of());
            when(taskRepository.existsByRunIdAndStatus(runId, "RUNNING")).thenReturn(false);
            when(nodeLogRepository.existsByRunIdAndStatus(runId, "RUNNING")).thenReturn(false);

            var completion = service.tryCompleteCancellation(runId);

            assertThat(completion.isCompleted()).isTrue();
            verify(runRepository).save(argThat(r -> r.getStatus() == PipelineRunStatus.CANCELLED));
            // 批量条件更新仍会执行，但没有任何未启动 Task 被命中 → 不发布 Task 事件
            when(taskRepository.cancelUnstartedByRunId(eq(runId), any())).thenReturn(0);
            verify(listener, never()).onTaskStatusChanged(any(), any(), any(), any());
        }

        @Test
        @DisplayName("收敛3：CANCELLING 有 RUNNING Task → 保持 CANCELLING，finishedAt 为 null")
        void cancellingWithRunningTaskStays() {
            convergingRunIs(PipelineRunStatus.CANCELLING);
            when(taskRepository.findByRunIdAndStatusIn(eq(runId), anyList())).thenReturn(List.of());
            when(nodeLogRepository.findByRunIdAndStatusIn(eq(runId), anyList())).thenReturn(List.of());
            when(taskRepository.existsByRunIdAndStatus(runId, "RUNNING")).thenReturn(true);

            var completion = service.tryCompleteCancellation(runId);

            assertThat(completion.isCompleted()).isFalse();
            assertThat(completion.getStatus()).isEqualTo(PipelineRunStatus.CANCELLING);
            verify(runRepository, never()).save(any());
            verify(listener, never()).onRunStatusChanged(any(), any(), any(), any());
        }

        @Test
        @DisplayName("收敛4：CANCELLING 有 RUNNING Attempt → 保持 CANCELLING")
        void cancellingWithRunningAttemptStays() {
            convergingRunIs(PipelineRunStatus.CANCELLING);
            when(taskRepository.findByRunIdAndStatusIn(eq(runId), anyList())).thenReturn(List.of());
            when(nodeLogRepository.findByRunIdAndStatusIn(eq(runId), anyList())).thenReturn(List.of());
            when(taskRepository.existsByRunIdAndStatus(runId, "RUNNING")).thenReturn(false);
            when(nodeLogRepository.existsByRunIdAndStatus(runId, "RUNNING")).thenReturn(true);

            var completion = service.tryCompleteCancellation(runId);

            assertThat(completion.isCompleted()).isFalse();
            verify(runRepository, never()).save(any());
        }

        @Test
        @DisplayName("收敛5：PENDING/QUEUED Task 实际取消 → 发布 Task CANCELLED 事件（errorMessage 空）")
        void convergingTasksPublishEvents() {
            convergingRunIs(PipelineRunStatus.CANCELLING);
            PipelineTask t1 = task("PENDING");
            when(taskRepository.findByRunIdAndStatusIn(eq(runId), anyList()))
                    .thenReturn(List.of(t1));
            when(taskRepository.cancelUnstartedByRunId(eq(runId), any())).thenReturn(1);
            when(nodeLogRepository.findByRunIdAndStatusIn(eq(runId), anyList())).thenReturn(List.of());
            when(taskRepository.existsByRunIdAndStatus(runId, "RUNNING")).thenReturn(false);
            when(nodeLogRepository.existsByRunIdAndStatus(runId, "RUNNING")).thenReturn(false);

            service.tryCompleteCancellation(runId);

            verify(listener).onTaskStatusChanged(eq(t1.getId()), eq(jobId),
                    eq("CANCELLED"), isNull());
        }

        @Test
        @DisplayName("收敛6：PENDING Attempt 实际取消 → 发布 finished(CANCELLED) 事件")
        void convergingPendingAttemptPublishesFinishedEvent() {
            convergingRunIs(PipelineRunStatus.CANCELLING);
            PipelineTaskNodeLog a = attempt("PENDING", null);
            when(taskRepository.findByRunIdAndStatusIn(eq(runId), anyList())).thenReturn(List.of());
            when(nodeLogRepository.findByRunIdAndStatusIn(eq(runId), anyList()))
                    .thenReturn(List.of(a));
            when(nodeLogRepository.cancelUnfinishedById(eq(a.getId()), any(), any(), any()))
                    .thenReturn(1);
            when(taskRepository.existsByRunIdAndStatus(runId, "RUNNING")).thenReturn(false);
            when(nodeLogRepository.existsByRunIdAndStatus(runId, "RUNNING")).thenReturn(false);

            service.tryCompleteCancellation(runId);

            var captor = ArgumentCaptor.forClass(
                    com.unifiedmedia.cms.pipeline.payload.NodeAttemptEvent.class);
            verify(listener).onNodeAttemptFinished(captor.capture());
            assertThat(captor.getValue().status()).isEqualTo("CANCELLED");
            assertThat(captor.getValue().attemptId()).isEqualTo(a.getId());
            assertThat(captor.getValue().jobId()).isEqualTo(jobId);
        }

        @Test
        @DisplayName("收敛7：RUNNING Task/Attempt 本阶段不强行覆盖（不在取消查询状态列表）")
        void runningChildrenNotForceCancelled() {
            convergingRunIs(PipelineRunStatus.CANCELLING);
            when(nodeLogRepository.findByRunIdAndStatusIn(eq(runId), eq(List.of("PENDING"))))
                    .thenReturn(List.of()); // 只查 PENDING（不含 RUNNING）
            when(taskRepository.findByRunIdAndStatusIn(eq(runId), eq(List.of("PENDING", "QUEUED"))))
                    .thenReturn(List.of());
            when(taskRepository.existsByRunIdAndStatus(runId, "RUNNING")).thenReturn(true);
            when(nodeLogRepository.existsByRunIdAndStatus(runId, "RUNNING")).thenReturn(true);

            service.tryCompleteCancellation(runId);

            // RUNNING 子项未被条件更新触碰
            verify(nodeLogRepository, never()).cancelUnfinishedById(any(), any(), any(), any());
            // RUNNING Task 不在 PENDING/QUEUED 快照中 → 不被批量更新覆盖
            when(taskRepository.findByRunIdAndStatusIn(eq(runId), eq(List.of("PENDING", "QUEUED"))))
                    .thenReturn(List.of());
            when(nodeLogRepository.findByRunIdAndStatusIn(eq(runId), anyList())).thenReturn(List.of());
            verify(taskRepository, never()).save(any());
        }

        @Test
        @DisplayName("收敛8：重复收敛幂等 — 第二次不发事件、不改 Run")
        void repeatedConvergenceIdempotent() {
            convergingRunIs(PipelineRunStatus.CANCELLING);
            when(taskRepository.findByRunIdAndStatusIn(eq(runId), anyList())).thenReturn(List.of());
            when(nodeLogRepository.findByRunIdAndStatusIn(eq(runId), anyList())).thenReturn(List.of());
            when(taskRepository.existsByRunIdAndStatus(runId, "RUNNING")).thenReturn(false);
            when(nodeLogRepository.existsByRunIdAndStatus(runId, "RUNNING")).thenReturn(false);

            service.tryCompleteCancellation(runId); // 第一次：CANCELLING → CANCELLED
            // 第二次：Run 已 CANCELLED
            var second = service.tryCompleteCancellation(runId);

            assertThat(second.isCompleted()).isTrue();
            assertThat(second.getCancelledTaskCount()).isEqualTo(0);
            verify(listener, times(1)).onRunStatusChanged(any(), any(), any(), any());
            verify(runRepository, times(1)).save(any());
        }

        @Test
        @DisplayName("收敛9：CANCELLED 再收敛 → 不修改时间和原因")
        void cancelledRunCompletionDoesNotMutate() {
            LocalDateTime originalFinished = LocalDateTime.now().minusMinutes(5);
            lockedRunIs(PipelineRun.builder().id(runId).jobId(jobId)
                    .status(PipelineRunStatus.CANCELLED)
                    .cancelRequestedAt(originalFinished.minusMinutes(10))
                    .finishedAt(originalFinished)
                    .statusMessage("原始原因").build());

            var completion = service.tryCompleteCancellation(runId);

            assertThat(completion.isCompleted()).isTrue();
            verify(runRepository, never()).save(any());
            verify(listener, never()).onRunStatusChanged(any(), any(), any(), any());
        }

        @Test
        @DisplayName("收敛10：普通 RUNNING / FAILED / SUCCESS Run 收敛 → 不被改写（无需收敛）")
        void nonCancellingRunNotTouched() {
            for (PipelineRunStatus status : List.of(PipelineRunStatus.RUNNING,
                    PipelineRunStatus.FAILED, PipelineRunStatus.SUCCESS)) {
                lockedRunIs(PipelineRun.builder().id(runId).jobId(jobId).status(status).build());
                var completion = service.tryCompleteCancellation(runId);
                assertThat(completion.isTouched()).isFalse();
            }
            verify(runRepository, never()).save(any());
            verify(taskRepository, never()).cancelUnstartedByRunId(any(), any());
        }

        @Test
        @DisplayName("收敛11：取消意图优先于聚合 — Task 含 FAILED/SUCCESS，Run 仍收敛为 CANCELLED")
        void cancellationIntentBeatsTaskAggregation() {
            convergingRunIs(PipelineRunStatus.CANCELLING);
            when(taskRepository.findByRunIdAndStatusIn(eq(runId), anyList())).thenReturn(List.of());
            when(nodeLogRepository.findByRunIdAndStatusIn(eq(runId), anyList())).thenReturn(List.of());
            // 现有 Task 已自然终态（一个 FAILED 一个 SUCCESS）——不阻止取消收敛
            when(taskRepository.existsByRunIdAndStatus(runId, "RUNNING")).thenReturn(false);
            when(nodeLogRepository.existsByRunIdAndStatus(runId, "RUNNING")).thenReturn(false);

            var completion = service.tryCompleteCancellation(runId);

            assertThat(completion.isCompleted()).isTrue();
            verify(runRepository).save(argThat(r -> r.getStatus() == PipelineRunStatus.CANCELLED
                    && r.getErrorMessage() == null)); // 绝不因 Task 失败把取消写为 FAILED
        }

        @Test
        @DisplayName("收敛12：Job 只有最新 Run 才更新投影（旧 Run 收敛不覆盖新投影）")
        void jobProjectionOnlyForLatestRun() {
            convergingRunIs(PipelineRunStatus.CANCELLING);
            when(taskRepository.findByRunIdAndStatusIn(eq(runId), anyList())).thenReturn(List.of());
            when(nodeLogRepository.findByRunIdAndStatusIn(eq(runId), anyList())).thenReturn(List.of());
            when(taskRepository.existsByRunIdAndStatus(runId, "RUNNING")).thenReturn(false);
            when(nodeLogRepository.existsByRunIdAndStatus(runId, "RUNNING")).thenReturn(false);
            // 存在更新的 Run（findJobIdById 预读返回的 jobId 相同，但投影 guard 检查最新 Run）
            when(runRepository.findFirstByJobIdOrderByCreatedAtDesc(jobId))
                    .thenReturn(Optional.of(PipelineRun.builder()
                            .id(UUID.randomUUID()).jobId(jobId)
                            .status(PipelineRunStatus.QUEUED).build()));

            service.tryCompleteCancellation(runId);

            // 最新 Run 是别的 Run → 本 Run 收敛不更新 Job 投影、不发 Job 事件
            verify(jobRepository, never()).save(any());
            verify(listener, never()).onJobStatusChanged(any(), any());
        }
    }

    @Nested
    @DisplayName("DEV-06C.2 单文件取消收敛（cancelCurrentExecution）")
    class CurrentExecutionCancellation {

        private UUID taskId;

        /** Run 处于给定取消流程状态（CANCELLING / CANCELLED） */
        private void cancellingRunIs(PipelineRunStatus status) {
            lockedRunIs(PipelineRun.builder().id(runId).jobId(jobId)
                    .status(status).cancelRequestedAt(LocalDateTime.now().minusMinutes(1))
                    .statusMessage("用户请求取消").build());
        }

        /** 单文件收敛的基础 stub：无活动子项（收敛入口直接推进 CANCELLED） */
        private void noResidualChildren() {
            when(taskRepository.findByRunIdAndStatusIn(eq(runId), anyList())).thenReturn(List.of());
            when(nodeLogRepository.findByRunIdAndStatusIn(eq(runId), anyList())).thenReturn(List.of());
            when(taskRepository.existsByRunIdAndStatus(runId, "RUNNING")).thenReturn(false);
            when(nodeLogRepository.existsByRunIdAndStatus(runId, "RUNNING")).thenReturn(false);
        }

        @BeforeEach
        void initTask() {
            taskId = UUID.randomUUID();
        }

        @Test
        @DisplayName("单文件1：RUNNING Run 中取消当前文件 → Task+当前轮次 Attempt 收敛 CANCELLED，Run 保持 CANCELLING")
        void cancelsCurrentTaskAndAttempts() {
            cancellingRunIs(PipelineRunStatus.CANCELLING);
            PipelineTask locked = PipelineTask.builder().id(taskId).jobId(jobId).runId(runId)
                    .filePath("/a.txt").status("RUNNING").currentAttemptNo(2).build();
            when(taskRepository.lockById(taskId)).thenReturn(Optional.of(locked));
            when(nodeLogRepository.findByTaskIdAndTaskAttemptNoOrderBySequenceNoAscIdAsc(taskId, 2))
                    .thenReturn(List.of(
                            attempt("RUNNING", LocalDateTime.now().minusSeconds(5)),
                            attempt("SUCCESS", LocalDateTime.now().minusSeconds(9))));
            when(taskRepository.cancelActiveById(eq(taskId), any())).thenReturn(1);
            when(nodeLogRepository.cancelUnfinishedById(any(), any(), any(), any())).thenReturn(1);
            // 收敛入口：仍有其他 RUNNING 子项 → 保持 CANCELLING
            when(taskRepository.existsByRunIdAndStatus(runId, "RUNNING")).thenReturn(true);

            var completion = service.cancelCurrentExecution(runId, taskId, 2);

            assertThat(completion.isTouched()).isTrue();
            assertThat(completion.isCompleted()).isFalse();
            // 当前 Task 被取消、历史 SUCCESS Attempt 不触碰
            verify(taskRepository).cancelActiveById(eq(taskId), any());
            verify(nodeLogRepository, times(1)).cancelUnfinishedById(any(), any(), any(), any());
            verify(listener, times(1)).onNodeAttemptFinished(argThat(e ->
                    "CANCELLED".equals(e.status())));
            verify(listener, times(1)).onTaskStatusChanged(eq(taskId), eq(jobId), eq("CANCELLED"), isNull());
        }

        @Test
        @DisplayName("单文件2：防漂移 — Task 不属于该 Run → 不做任何修改")
        void antiDriftTaskOfOtherRun() {
            cancellingRunIs(PipelineRunStatus.CANCELLING);
            PipelineTask foreign = PipelineTask.builder().id(taskId).jobId(jobId)
                    .runId(UUID.randomUUID()).filePath("/x.txt").status("RUNNING").build();
            when(taskRepository.lockById(taskId)).thenReturn(Optional.of(foreign));

            var completion = service.cancelCurrentExecution(runId, taskId, 1);

            assertThat(completion.isTouched()).isFalse();
            verify(taskRepository, never()).cancelActiveById(any(), any());
            verify(nodeLogRepository, never()).cancelUnfinishedById(any(), any(), any(), any());
            verify(listener, never()).onTaskStatusChanged(any(), any(), any(), any());
        }

        @Test
        @DisplayName("单文件3：历史轮次 Attempt 与终态 Attempt 绝不触碰（仅当前轮次活动态）")
        void onlyCurrentRoundActiveAttemptsTouched() {
            cancellingRunIs(PipelineRunStatus.CANCELLING);
            PipelineTask locked = PipelineTask.builder().id(taskId).jobId(jobId).runId(runId)
                    .filePath("/a.txt").status("RUNNING").currentAttemptNo(3).build();
            when(taskRepository.lockById(taskId)).thenReturn(Optional.of(locked));
            // 查询按轮次过滤（round=3）：返回的 Attempt 已是终态 CANCELLED → 不再更新
            when(nodeLogRepository.findByTaskIdAndTaskAttemptNoOrderBySequenceNoAscIdAsc(taskId, 3))
                    .thenReturn(List.of(attempt("CANCELLED", null)));
            noResidualChildren();

            service.cancelCurrentExecution(runId, taskId, 3);

            // 已 CANCELLED 的 Attempt 不再更新；Task 仍活动态被正常取消（Run 收敛不依赖此断言）
            verify(nodeLogRepository, never()).cancelUnfinishedById(any(), any(), any(), any());
            verify(listener, never()).onNodeAttemptFinished(any());
        }

        @Test
        @DisplayName("单文件4：Run 已 CANCELLED 但残留 RUNNING 子项 → 仍幂等清理（不报错）")
        void cancelledRunWithResidualChildrenStillCleaned() {
            cancellingRunIs(PipelineRunStatus.CANCELLED);
            PipelineTask locked = PipelineTask.builder().id(taskId).jobId(jobId).runId(runId)
                    .filePath("/a.txt").status("RUNNING").currentAttemptNo(1).build();
            when(taskRepository.lockById(taskId)).thenReturn(Optional.of(locked));
            when(nodeLogRepository.findByTaskIdAndTaskAttemptNoOrderBySequenceNoAscIdAsc(taskId, 1))
                    .thenReturn(List.of(attempt("RUNNING", LocalDateTime.now().minusSeconds(2))));
            when(taskRepository.cancelActiveById(eq(taskId), any())).thenReturn(1);
            when(nodeLogRepository.cancelUnfinishedById(any(), any(), any(), any())).thenReturn(1);
            noResidualChildren();

            var completion = service.cancelCurrentExecution(runId, taskId, 1);

            // 残留活动态仍被幂等清理，且收敛入口被推进（Run 已 CANCELLED → 幂等确认）
            verify(taskRepository).cancelActiveById(eq(taskId), any());
            verify(nodeLogRepository, times(1)).cancelUnfinishedById(any(), any(), any(), any());
            assertThat(completion.isTouched()).isTrue();
        }

        @Test
        @DisplayName("单文件5：重复收敛幂等 — 第二次调用不重复发事件、不重复命中")
        void repeatedConvergenceIdempotent() {
            cancellingRunIs(PipelineRunStatus.CANCELLING);
            PipelineTask locked = PipelineTask.builder().id(taskId).jobId(jobId).runId(runId)
                    .filePath("/a.txt").status("CANCELLED").currentAttemptNo(1).build();
            when(taskRepository.lockById(taskId)).thenReturn(Optional.of(locked));
            when(nodeLogRepository.findByTaskIdAndTaskAttemptNoOrderBySequenceNoAscIdAsc(taskId, 1))
                    .thenReturn(List.of(attempt("CANCELLED", null)));
            noResidualChildren();

            service.cancelCurrentExecution(runId, taskId, 1);
            service.cancelCurrentExecution(runId, taskId, 1);

            // Task 已 CANCELLED、Attempt 已 CANCELLED → 两次调用均零命中、零事件
            verify(taskRepository, never()).cancelActiveById(any(), any());
            verify(nodeLogRepository, never()).cancelUnfinishedById(any(), any(), any(), any());
            verify(listener, never()).onNodeAttemptFinished(any());
            verify(listener, never()).onTaskStatusChanged(any(), any(), any(), any());
        }
    }
}
