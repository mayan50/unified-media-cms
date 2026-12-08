package com.unifiedmedia.cms.pipeline.run;

import com.unifiedmedia.cms.entity.PipelineJob;
import com.unifiedmedia.cms.entity.PipelineRun;
import com.unifiedmedia.cms.entity.PipelineRunStatus;
import com.unifiedmedia.cms.entity.PipelineTask;
import com.unifiedmedia.cms.pipeline.spi.PipelineEventListener;
import com.unifiedmedia.cms.repository.PipelineJobRepository;
import com.unifiedmedia.cms.repository.PipelineRunRepository;
import com.unifiedmedia.cms.repository.PipelineTaskRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * markRunFailed / failAttemptedTask 失败收口的单元测试（纯 Mockito，锁定分支与事件契约）。
 * <p>
 * 真实持久化上下文的一级缓存陈旧性与双事务死锁证明不在本类 —— 由
 * {@link MarkRunFailedConcurrencyIntegrationTest} 以真实 PostgreSQL 双事务交错覆盖
 * （审查明确要求不能用 Mockito 返回两个对象代替真实持久化上下文验证）。
 * 本类只验证：标量定位 → Job→Run（→Task）锁序、锁内标量权威状态决策、
 * 孤儿收口边界与事件契约。
 */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class MarkRunFailedClosureTest {

    @Mock private PipelineRunRepository runRepository;
    @Mock private PipelineJobRepository jobRepository;
    @Mock private PipelineTaskRepository taskRepository;
    @Mock private PipelineEventListener listener;

    private PipelineRunService service;
    private final UUID jobId = UUID.randomUUID();
    private final UUID runId = UUID.randomUUID();
    private PipelineJob job;

    @BeforeEach
    void setUp() {
        service = new PipelineRunService(runRepository, jobRepository, taskRepository,
                List.of(listener),
                new com.unifiedmedia.cms.security.SensitiveConfigSanitizer(
                        org.mockito.Mockito.mock(com.unifiedmedia.cms.plugin.PluginConfigurationSchemas.class)),
                new com.unifiedmedia.cms.plugin.PluginRuntimeGate());
        job = PipelineJob.builder().id(jobId).name("j").status("RUNNING").build();
        lenient().when(jobRepository.findById(jobId)).thenReturn(Optional.of(job));
    }

    private PipelineRun run(PipelineRunStatus status) {
        return PipelineRun.builder().id(runId).jobId(jobId).status(status).build();
    }

    private PipelineTask task(String status) {
        return PipelineTask.builder().id(UUID.randomUUID()).jobId(jobId).runId(runId)
                .filePath("/books/" + status + ".epub").inputContentHash("h-" + status)
                .currentAttemptNo(1)
                .organizationOutcome(new LinkedHashMap<>(Map.of("version", 1)))
                .status(status).build();
    }

    /**
     * 失败收口统一入口桩：标量 jobId 定位 → Job 行锁 → Run 行锁 → 锁内标量权威状态。
     * 注意 lockById 返回的实体状态与权威标量可以刻意不一致，用于证明决策只信任标量。
     */
    private void stubClosureEntry(PipelineRun lockedEntity, PipelineRunStatus authoritativeStatus) {
        when(runRepository.findJobIdById(runId)).thenReturn(Optional.of(jobId));
        when(runRepository.lockJobForUpdate(jobId)).thenReturn(Optional.of(jobId));
        when(runRepository.lockById(runId)).thenReturn(Optional.of(lockedEntity));
        when(runRepository.findStatusById(runId)).thenReturn(Optional.of(authoritativeStatus));
    }

    @Nested
    @DisplayName("失败收口：未开始任务在同事务收敛为 CANCELLED")
    class FailureClosure {

        @Test
        @DisplayName("RUNNING Run 兜底失败 → Run FAILED；PENDING/QUEUED 收敛且留 RUN_FAILURE_AUTO_CLOSE 事实")
        void unstartedTasksConvergeInSameTransaction() {
            PipelineRun running = run(PipelineRunStatus.RUNNING);
            stubClosureEntry(running, PipelineRunStatus.RUNNING);

            PipelineTask pending = task("PENDING");
            PipelineTask queued = task("QUEUED");
            PipelineTask success = task("SUCCESS");
            PipelineTask warned = task("WARN");
            PipelineTask executing = task("RUNNING");
            when(taskRepository.findByRunIdAndStatusIn(eq(runId), anyList()))
                    .thenReturn(List.of(pending, queued));
            when(taskRepository.cancelUnstartedByRunId(eq(runId), any())).thenReturn(2);

            service.markRunFailed(runId, "调度边界异常");

            // Run 终态与诊断
            assertThat(running.getStatus()).isEqualTo(PipelineRunStatus.FAILED);
            assertThat(running.getErrorMessage()).isEqualTo("调度边界异常");
            assertThat(running.getFinishedAt()).isNotNull();
            verify(runRepository).save(running);

            // 仅未开始任务被追加结束事实并保存；冻结输入不动
            for (PipelineTask t : List.of(pending, queued)) {
                @SuppressWarnings("unchecked")
                Map<String, Object> termination = (Map<String, Object>)
                        t.getOrganizationOutcome().get("termination");
                assertThat(termination).containsEntry(
                        "origin", PipelineRunCancellationService.ORIGIN_RUN_FAILURE);
                assertThat(termination.get("reason").toString()).contains("调度边界异常");
                assertThat(termination).containsEntry("previousStatus", t.getStatus());
                assertThat(t.getFilePath()).startsWith("/books/");
                assertThat(t.getInputContentHash()).startsWith("h-");
                assertThat(t.getCurrentAttemptNo()).isEqualTo(1);
                assertThat(t.getErrorMessage()).isNull();
                verify(taskRepository).save(t);
            }
            verify(taskRepository, times(1)).cancelUnstartedByRunId(eq(runId), any());

            // 终态/执行中兄弟不触碰
            verify(taskRepository, never()).save(success);
            verify(taskRepository, never()).save(warned);
            verify(taskRepository, never()).save(executing);

            // 事件：每个收敛任务一个 CANCELLED，Run 一个 FAILED
            verify(listener, times(2)).onTaskStatusChanged(any(), eq(jobId),
                    eq("CANCELLED"), eq(null));
            verify(listener).onRunStatusChanged(runId, jobId, "FAILED", "调度边界异常");

            // Job 投影失败（Job 行锁在本事务内持有）
            assertThat(job.getStatus()).isEqualTo("FAILED");
            assertThat(job.getErrorMessage()).isEqualTo("调度边界异常");
            verify(jobRepository).save(job);
            // 锁序契约：Job 锁先于 Run 锁，不存在 Run 预读
            verify(runRepository).lockJobForUpdate(jobId);
            verify(runRepository, never()).findById(any());
        }

        @Test
        @DisplayName("无未开始任务 → 不做任何 Task 写入，Run 仍正常判 FAILED")
        void noUnstartedNoTaskWrites() {
            PipelineRun running = run(PipelineRunStatus.RUNNING);
            stubClosureEntry(running, PipelineRunStatus.RUNNING);
            when(taskRepository.findByRunIdAndStatusIn(eq(runId), anyList()))
                    .thenReturn(List.of());

            service.markRunFailed(runId, "图解析失败");

            assertThat(running.getStatus()).isEqualTo(PipelineRunStatus.FAILED);
            verify(taskRepository, never()).cancelUnstartedByRunId(any(), any());
            verify(taskRepository, never()).save(any(PipelineTask.class));
            verify(listener, never()).onTaskStatusChanged(any(), any(), any(), any());
            verify(listener).onRunStatusChanged(runId, jobId, "FAILED", "图解析失败");
        }

        @Test
        @DisplayName("失败原因为空 → 结束事实回退默认原因，不写空 reason")
        void blankFailureMessageFallsBackToDefaultReason() {
            PipelineRun running = run(PipelineRunStatus.RUNNING);
            stubClosureEntry(running, PipelineRunStatus.RUNNING);
            PipelineTask pending = task("PENDING");
            when(taskRepository.findByRunIdAndStatusIn(eq(runId), anyList()))
                    .thenReturn(List.of(pending));

            service.markRunFailed(runId, "  ");

            @SuppressWarnings("unchecked")
            Map<String, Object> termination = (Map<String, Object>)
                    pending.getOrganizationOutcome().get("termination");
            assertThat(termination.get("reason"))
                    .isEqualTo(PipelineRunCancellationService.DEFAULT_TERMINATE_REASON);
        }
    }

    @Nested
    @DisplayName("取消/终态竞态：失败边界以锁内标量权威状态决策，不覆盖并发决定")
    class CancellationRace {

        @Test
        @DisplayName("权威标量为 CANCELLING（即使锁内实体看似 RUNNING）→ 取消意图优先，无保存/无收敛/无事件")
        void authoritativeCancellingScalarWins() {
            // lockById 实体是被一级缓存污染的陈旧 RUNNING，标量投影才是数据库真相
            PipelineRun staleEntity = run(PipelineRunStatus.RUNNING);
            stubClosureEntry(staleEntity, PipelineRunStatus.CANCELLING);

            service.markRunFailed(runId, "并发失败信号");

            assertThat(staleEntity.getStatus()).isEqualTo(PipelineRunStatus.RUNNING);
            verify(runRepository, never()).save(any());
            verify(jobRepository, never()).save(any());
            verify(taskRepository, never()).findByRunIdAndStatusIn(any(), anyList());
            verify(taskRepository, never()).cancelUnstartedByRunId(any(), any());
            verify(listener, never()).onRunStatusChanged(any(), any(), any(), any());
        }

        @Test
        @DisplayName("权威标量为 CANCELLED（取消已收敛完成）→ 不覆盖终态")
        void authoritativeCancelledScalarWins() {
            PipelineRun staleEntity = run(PipelineRunStatus.RUNNING);
            stubClosureEntry(staleEntity, PipelineRunStatus.CANCELLED);

            service.markRunFailed(runId, "并发失败信号");

            assertThat(staleEntity.getStatus()).isEqualTo(PipelineRunStatus.RUNNING);
            verify(runRepository, never()).save(any());
            verifyNoInteractions(taskRepository);
        }

        @Test
        @DisplayName("权威标量为其他终态（SUCCESS）→ 静默早退，不拿 Task 锁、不写任何状态")
        void terminalScalarEarlyReturn() {
            PipelineRun locked = run(PipelineRunStatus.SUCCESS);
            stubClosureEntry(locked, PipelineRunStatus.SUCCESS);

            service.markRunFailed(runId, "迟到的失败信号");

            verify(runRepository, never()).save(any());
            verify(jobRepository, never()).save(any());
            verifyNoInteractions(taskRepository);
            verifyNoInteractions(listener);
        }

        @Test
        @DisplayName("Run 不存在（标量 jobId 定位为空）→ 静默返回，不拿任何行锁、无副作用")
        void runNotFoundIsNoOp() {
            when(runRepository.findJobIdById(runId)).thenReturn(Optional.empty());

            service.markRunFailed(runId, "x");

            verify(runRepository, never()).lockJobForUpdate(any());
            verify(runRepository, never()).lockById(any());
            verify(runRepository, never()).save(any());
            verifyNoInteractions(taskRepository);
            verifyNoInteractions(listener);
        }

        @Test
        @DisplayName("Job 行锁空为尽力而为：仍锁 Run 并由标量状态把关；权威为终态则无写入")
        void missingJobLockStillGuardedByRunLockAndScalarStatus() {
            PipelineRun locked = run(PipelineRunStatus.CANCELLED);
            when(runRepository.findJobIdById(runId)).thenReturn(Optional.of(jobId));
            when(runRepository.lockJobForUpdate(jobId)).thenReturn(Optional.empty());
            when(runRepository.lockById(runId)).thenReturn(Optional.of(locked));
            when(runRepository.findStatusById(runId)).thenReturn(Optional.of(PipelineRunStatus.CANCELLED));

            service.markRunFailed(runId, "x");

            // 即便 Job 行锁缺失，Run 锁与锁内标量权威状态仍构成完整防覆盖屏障
            verify(runRepository).lockById(runId);
            verify(runRepository, never()).save(any());
            verify(jobRepository, never()).save(any());
            verifyNoInteractions(taskRepository);
        }
    }

    @Nested
    @DisplayName("派发层边界：已尝试但未 begin 的目标任务 → FAILED")
    class PreBeginFailure {

        @Test
        @DisplayName("RUNNING Run + PENDING 目标：落 FAILED + 安全原因，追加 EXECUTION_PRE_BEGIN 事实且冻结输入不动")
        @SuppressWarnings("unchecked")
        void pendingTargetFailsBeforeBegin() {
            PipelineTask pending = task("PENDING");
            stubClosureEntry(run(PipelineRunStatus.RUNNING), PipelineRunStatus.RUNNING);
            when(taskRepository.lockById(pending.getId())).thenReturn(Optional.of(pending));
            when(taskRepository.failUnstartedById(eq(pending.getId()), any(), any())).thenReturn(1);

            service.failAttemptedTask(runId, pending.getId(), "所选本地路径不存在或无法访问");

            assertThat(pending.getStatus()).isEqualTo("PENDING"); // 条件 UPDATE 不改内存实体，以事件/回执为准
            Map<String, Object> failure = (Map<String, Object>) pending.getOrganizationOutcome().get("executionFailure");
            assertThat(failure).containsEntry("origin", PipelineRunCancellationService.ORIGIN_PRE_BEGIN_FAILURE)
                    .containsEntry("reason", "所选本地路径不存在或无法访问")
                    .containsEntry("previousStatus", "PENDING");
            assertThat(pending.getFilePath()).isEqualTo("/books/PENDING.epub");
            assertThat(pending.getInputContentHash()).isEqualTo("h-PENDING");
            verify(taskRepository).save(pending);
            verify(taskRepository).failUnstartedById(eq(pending.getId()),
                    eq("所选本地路径不存在或无法访问"), any());
            verify(listener).onTaskStatusChanged(pending.getId(), jobId, "FAILED",
                    "所选本地路径不存在或无法访问");
            // 锁序契约：Job → Run → Task
            verify(runRepository).lockJobForUpdate(jobId);
            verify(runRepository).lockById(runId);
            verify(taskRepository).lockById(pending.getId());
            verify(runRepository, never()).findById(any());
        }

        @Test
        @DisplayName("QUEUED 目标 + 空白原因：使用兜底原因，仍可收口")
        void queuedTargetBlankReasonUsesFallback() {
            PipelineTask queued = task("QUEUED");
            stubClosureEntry(run(PipelineRunStatus.RUNNING), PipelineRunStatus.RUNNING);
            when(taskRepository.lockById(queued.getId())).thenReturn(Optional.of(queued));
            when(taskRepository.failUnstartedById(eq(queued.getId()), any(), any())).thenReturn(1);

            service.failAttemptedTask(runId, queued.getId(), "  ");

            verify(taskRepository).failUnstartedById(eq(queued.getId()),
                    eq("任务执行失败（未开始即退出）"), any());
            verify(listener).onTaskStatusChanged(eq(queued.getId()), eq(jobId), eq("FAILED"),
                    eq("任务执行失败（未开始即退出）"));
        }

        @Test
        @DisplayName("权威标量 CANCELLING：取消优先，目标不被改写为 FAILED、无事件、不拿 Task 锁")
        void cancellingRunWinsOverFailure() {
            PipelineTask pending = task("PENDING");
            stubClosureEntry(run(PipelineRunStatus.RUNNING), PipelineRunStatus.CANCELLING);

            service.failAttemptedTask(runId, pending.getId(), "来源缺失");

            verify(taskRepository, never()).lockById(any());
            verify(taskRepository, never()).failUnstartedById(any(), any(), any());
            verifyNoInteractions(listener);
        }

        @Test
        @DisplayName("CANCELLED/终态 Run：静默让位，留给取消收敛或保持终态")
        void cancelledRunIsNoOp() {
            PipelineTask pending = task("PENDING");
            stubClosureEntry(run(PipelineRunStatus.RUNNING), PipelineRunStatus.CANCELLED);

            service.failAttemptedTask(runId, pending.getId(), "来源缺失");

            verify(taskRepository, never()).failUnstartedById(any(), any(), any());
            verifyNoInteractions(listener);
        }

        @Test
        @DisplayName("Run 已不存在（标量定位为空）：静默返回，不拿锁、不抛异常")
        void runGoneIsNoOp() {
            when(runRepository.findJobIdById(runId)).thenReturn(Optional.empty());

            service.failAttemptedTask(runId, UUID.randomUUID(), "x");

            verify(runRepository, never()).lockJobForUpdate(any());
            verify(runRepository, never()).lockById(any());
            verify(taskRepository, never()).lockById(any());
            verifyNoInteractions(listener);
        }

        @Test
        @DisplayName("Task 已被删除（恢复竞态）：无副作用、不抛异常")
        void taskDeletedIsNoOp() {
            stubClosureEntry(run(PipelineRunStatus.RUNNING), PipelineRunStatus.RUNNING);
            when(taskRepository.lockById(any())).thenReturn(Optional.empty());

            service.failAttemptedTask(runId, UUID.randomUUID(), "待恢复文件不存在");

            verify(taskRepository, never()).failUnstartedById(any(), any(), any());
            verifyNoInteractions(listener);
        }

        @Test
        @DisplayName("Task 不属于本 Run：拒绝写入，避免跨 Run 误伤")
        void foreignTaskRejected() {
            PipelineTask foreign = PipelineTask.builder().id(UUID.randomUUID()).jobId(jobId)
                    .runId(UUID.randomUUID()).status("PENDING")
                    .organizationOutcome(new LinkedHashMap<>(Map.of("version", 1))).build();
            stubClosureEntry(run(PipelineRunStatus.RUNNING), PipelineRunStatus.RUNNING);
            when(taskRepository.lockById(foreign.getId())).thenReturn(Optional.of(foreign));

            service.failAttemptedTask(runId, foreign.getId(), "x");

            verify(taskRepository, never()).failUnstartedById(any(), any(), any());
            verifyNoInteractions(listener);
        }

        @Test
        @DisplayName("RUNNING/终态 Task 不命中：活动执行保护与终态不可变")
        void runningOrTerminalTaskSkipped() {
            PipelineTask running = task("RUNNING");
            stubClosureEntry(run(PipelineRunStatus.RUNNING), PipelineRunStatus.RUNNING);
            when(taskRepository.lockById(running.getId())).thenReturn(Optional.of(running));

            service.failAttemptedTask(runId, running.getId(), "x");

            verify(taskRepository, never()).failUnstartedById(any(), any(), any());
            verifyNoInteractions(listener);
        }

        @Test
        @DisplayName("条件更新零命中（并发漂移）：不发 FAILED 事件")
        void zeroHitEmitsNoEvent() {
            PipelineTask pending = task("PENDING");
            stubClosureEntry(run(PipelineRunStatus.RUNNING), PipelineRunStatus.RUNNING);
            when(taskRepository.lockById(pending.getId())).thenReturn(Optional.of(pending));
            when(taskRepository.failUnstartedById(any(), any(), any())).thenReturn(0);

            service.failAttemptedTask(runId, pending.getId(), "x");

            verifyNoInteractions(listener);
        }

        @Test
        @DisplayName("taskId 为 null：直接返回，不锁 Job/Run/Task")
        void nullTaskIdIsNoOp() {
            service.failAttemptedTask(runId, null, "x");

            verify(runRepository, never()).findJobIdById(any());
            verify(runRepository, never()).lockById(any());
            verifyNoInteractions(taskRepository);
            verifyNoInteractions(listener);
        }
    }
}
