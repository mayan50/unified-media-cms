package com.unifiedmedia.cms.pipeline.run;

import com.unifiedmedia.cms.entity.PipelineJob;
import com.unifiedmedia.cms.entity.PipelineRun;
import com.unifiedmedia.cms.entity.PipelineRunStatus;
import com.unifiedmedia.cms.entity.PipelineTask;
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
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;
import org.junit.jupiter.api.extension.ExtendWith;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;

/**
 * 终态运行内"从未开始"任务显式结束的单元测试（纯 Mockito，无数据库）。
 * 覆盖：守卫、幂等、活动执行保护、兄弟任务隔离、结束事实落库与事件、
 * 以及 PENDING_ARBITRATION 取消时未开始兄弟任务的收敛回归。
 */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class TaskTerminationServiceTest {

    @Mock private PipelineRunRepository runRepository;
    @Mock private PipelineJobRepository jobRepository;
    @Mock private PipelineTaskRepository taskRepository;
    @Mock private PipelineTaskNodeLogRepository nodeLogRepository;
    @Mock private PipelineEventListener listener;

    private PipelineRunCancellationService service;
    private final UUID jobId = UUID.randomUUID();
    private final UUID runId = UUID.randomUUID();
    private PipelineRun run;

    @BeforeEach
    void setUp() {
        PipelineRunService realRunService = new PipelineRunService(
                runRepository, jobRepository, taskRepository, List.of(),
                new com.unifiedmedia.cms.security.SensitiveConfigSanitizer(
                        mock(com.unifiedmedia.cms.plugin.PluginConfigurationSchemas.class)),
                new com.unifiedmedia.cms.plugin.PluginRuntimeGate());
        service = new PipelineRunCancellationService(runRepository, jobRepository, taskRepository,
                nodeLogRepository, realRunService, List.of(listener));
        run = PipelineRun.builder().id(runId).jobId(jobId).status(PipelineRunStatus.FAILED).build();
        lenient().when(runRepository.findJobIdById(runId)).thenReturn(Optional.of(jobId));
        lenient().when(runRepository.lockJobForUpdate(jobId)).thenReturn(Optional.of(jobId));
        lenient().when(runRepository.lockById(runId)).thenReturn(Optional.of(run));
    }

    private PipelineTask task(String status) {
        return PipelineTask.builder().id(UUID.randomUUID()).jobId(jobId).runId(runId)
                .filePath("/books/a.epub").inputContentHash("hash-a").currentAttemptNo(1)
                .organizationOutcome(new java.util.LinkedHashMap<>(java.util.Map.of("version", 1)))
                .status(status).build();
    }

    private PipelineTaskRepository.RunJobLocator locator(UUID taskId) {
        return new PipelineTaskRepository.RunJobLocator() {
            @Override public UUID getRunId() { return runId; }
            @Override public UUID getJobId() { return jobId; }
        };
    }

    @Nested
    @DisplayName("terminateUnstartedTask：单个未开始任务的显式结束")
    class SingleTask {

        @Test
        @DisplayName("FAILED 运行内 PENDING 任务 → CANCELLED，结束事实落库、事件发布、冻结输入不动")
        void pendingTaskInFailedRunIsCancelledWithReason() {
            PipelineTask pending = task("PENDING");
            when(taskRepository.findRunJobLocatorById(pending.getId())).thenReturn(Optional.of(locator(pending.getId())));
            when(taskRepository.lockById(pending.getId())).thenReturn(Optional.of(pending));
            when(taskRepository.cancelUnstartedById(eq(pending.getId()), any())).thenReturn(1);

            var result = service.terminateUnstartedTask(pending.getId(), "删除前结束");

            assertThat(result.isTransitioned()).isTrue();
            assertThat(result.getCancelledTaskCount()).isEqualTo(1);
            assertThat(result.getRunStatus()).isEqualTo(PipelineRunStatus.FAILED);
            // 条件 UPDATE 由仓储执行（Mock 不改内存实体）；CANCELLED 落库以条件更新命中为准
            @SuppressWarnings("unchecked")
            java.util.Map<String, Object> termination = (java.util.Map<String, Object>)
                    pending.getOrganizationOutcome().get("termination");
            assertThat(termination).containsEntry("origin", "MANUAL_TERMINATE")
                    .containsEntry("reason", "删除前结束")
                    .containsEntry("previousStatus", "PENDING");
            // 冻结输入与轮次原样保留
            assertThat(pending.getFilePath()).isEqualTo("/books/a.epub");
            assertThat(pending.getInputContentHash()).isEqualTo("hash-a");
            assertThat(pending.getCurrentAttemptNo()).isEqualTo(1);
            assertThat(pending.getErrorMessage()).isNull();
            verify(taskRepository).save(pending);
            verify(taskRepository).cancelUnstartedById(eq(pending.getId()), any());
            verify(listener).onTaskStatusChanged(pending.getId(), jobId, "CANCELLED", null);
            // Run 终态不被改写、Job 投影不被动
            assertThat(run.getStatus()).isEqualTo(PipelineRunStatus.FAILED);
            verify(runRepository, never()).save(any());
            verify(jobRepository, never()).save(any());
        }

        @Test
        @DisplayName("QUEUED 任务同样可结束；空白原因回退默认原因")
        void queuedTaskAndDefaultReason() {
            PipelineTask queued = task("QUEUED");
            when(taskRepository.findRunJobLocatorById(queued.getId())).thenReturn(Optional.of(locator(queued.getId())));
            when(taskRepository.lockById(queued.getId())).thenReturn(Optional.of(queued));
            when(taskRepository.cancelUnstartedById(eq(queued.getId()), any())).thenReturn(1);

            service.terminateUnstartedTask(queued.getId(), "  ");

            @SuppressWarnings("unchecked")
            java.util.Map<String, Object> termination = (java.util.Map<String, Object>)
                    queued.getOrganizationOutcome().get("termination");
            assertThat(termination.get("reason")).isEqualTo(
                    PipelineRunCancellationService.DEFAULT_TERMINATE_REASON);
        }

        @Test
        @DisplayName("幂等：任务已终态时零命中、无事件、无副作用")
        void idempotentOnTerminalTask() {
            PipelineTask cancelled = task("CANCELLED");
            when(taskRepository.findRunJobLocatorById(cancelled.getId())).thenReturn(Optional.of(locator(cancelled.getId())));
            when(taskRepository.lockById(cancelled.getId())).thenReturn(Optional.of(cancelled));

            var result = service.terminateUnstartedTask(cancelled.getId(), null);

            assertThat(result.isTransitioned()).isFalse();
            assertThat(result.getCancelledTaskCount()).isZero();
            verify(taskRepository, never()).cancelUnstartedById(any(), any());
            verify(taskRepository, never()).save(any());
            verify(listener, never()).onTaskStatusChanged(any(), any(), any(), any());
        }

        @Test
        @DisplayName("活动执行保护：RUNNING 任务拒绝结束，不做任何写入")
        void runningTaskRejected() {
            PipelineTask running = task("RUNNING");
            when(taskRepository.findRunJobLocatorById(running.getId())).thenReturn(Optional.of(locator(running.getId())));
            when(taskRepository.lockById(running.getId())).thenReturn(Optional.of(running));

            assertThatThrownBy(() -> service.terminateUnstartedTask(running.getId(), null))
                    .isInstanceOf(TaskTerminationRejectedException.class)
                    .hasMessageContaining("执行");
            verify(taskRepository, never()).cancelUnstartedById(any(), any());
            verify(taskRepository, never()).save(any());
            verifyNoInteractions(listener);
        }

        @Test
        @DisplayName("任务不存在 → RunNotFoundException（404 语义）")
        void missingTaskRejected() {
            UUID id = UUID.randomUUID();
            when(taskRepository.findRunJobLocatorById(id)).thenReturn(Optional.empty());
            assertThatThrownBy(() -> service.terminateUnstartedTask(id, null))
                    .isInstanceOf(RunNotFoundException.class);
        }

        @Test
        @DisplayName("任务归属运行漂移 → 拒绝")
        void driftRejected() {
            PipelineTask pending = task("PENDING");
            pending.setRunId(UUID.randomUUID());
            when(taskRepository.findRunJobLocatorById(pending.getId())).thenReturn(Optional.of(locator(pending.getId())));
            when(taskRepository.lockById(pending.getId())).thenReturn(Optional.of(pending));
            assertThatThrownBy(() -> service.terminateUnstartedTask(pending.getId(), null))
                    .isInstanceOf(TaskTerminationRejectedException.class);
            verify(taskRepository, never()).cancelUnstartedById(any(), any());
        }
    }

    @Nested
    @DisplayName("运行级守卫：活跃/待裁决运行拒绝，终态运行放行")
    class RunGuards {

        @ParameterizedTest
        @EnumSource(value = PipelineRunStatus.class, names = {"QUEUED", "RUNNING", "CANCELLING"})
        @DisplayName("活跃运行的单任务/整运行结束一律拒绝")
        void activeRunRejected(PipelineRunStatus status) {
            run.setStatus(status);
            PipelineTask pending = task("PENDING");
            when(taskRepository.findRunJobLocatorById(pending.getId())).thenReturn(Optional.of(locator(pending.getId())));

            assertThatThrownBy(() -> service.terminateUnstartedTask(pending.getId(), null))
                    .isInstanceOf(TaskTerminationRejectedException.class);
            assertThatThrownBy(() -> service.terminateUnstartedTasks(runId, null))
                    .isInstanceOf(TaskTerminationRejectedException.class);
            verify(taskRepository, never()).cancelUnstartedById(any(), any());
            verify(taskRepository, never()).cancelUnstartedByRunId(any(), any());
        }

        @Test
        @DisplayName("PENDING_ARBITRATION 运行引导走取消能力，不提供结束旁路")
        void arbitrationRunRejected() {
            run.setStatus(PipelineRunStatus.PENDING_ARBITRATION);
            PipelineTask pending = task("PENDING");
            when(taskRepository.findRunJobLocatorById(pending.getId())).thenReturn(Optional.of(locator(pending.getId())));

            assertThatThrownBy(() -> service.terminateUnstartedTask(pending.getId(), null))
                    .isInstanceOf(TaskTerminationRejectedException.class)
                    .hasMessageContaining("裁决");
            assertThatThrownBy(() -> service.terminateUnstartedTasks(runId, null))
                    .isInstanceOf(TaskTerminationRejectedException.class);
        }

        @Test
        @DisplayName("CANCELLED 运行的残留 PENDING 允许显式清理（无需重启）")
        void cancelledRunResidueAllowed() {
            run.setStatus(PipelineRunStatus.CANCELLED);
            PipelineTask pending = task("PENDING");
            when(taskRepository.findRunJobLocatorById(pending.getId())).thenReturn(Optional.of(locator(pending.getId())));
            when(taskRepository.lockById(pending.getId())).thenReturn(Optional.of(pending));
            when(taskRepository.cancelUnstartedById(eq(pending.getId()), any())).thenReturn(1);

            var result = service.terminateUnstartedTask(pending.getId(), null);
            assertThat(result.getRunStatus()).isEqualTo(PipelineRunStatus.CANCELLED);
            assertThat(result.isTransitioned()).isTrue();
        }
    }

    @Nested
    @DisplayName("terminateUnstartedTasks：运行级批量结束")
    class RunLevel {

        @Test
        @DisplayName("仅结束 PENDING/QUEUED，终态兄弟任务与运行状态不触碰")
        void onlyUnstartedConverge() {
            PipelineTask pending = task("PENDING");
            PipelineTask queued = task("QUEUED");
            PipelineTask success = task("SUCCESS");
            PipelineTask failed = task("FAILED");
            PipelineTask warned = task("WARN");
            when(taskRepository.findByRunIdAndStatusIn(eq(runId), anyList()))
                    .thenReturn(List.of(pending, queued));
            when(taskRepository.existsByRunIdAndStatus(runId, "RUNNING")).thenReturn(false);
            when(taskRepository.cancelUnstartedByRunId(eq(runId), any())).thenReturn(2);

            var result = service.terminateUnstartedTasks(runId, null);

            assertThat(result.getCancelledTaskCount()).isEqualTo(2);
            verify(taskRepository).save(pending);
            verify(taskRepository).save(queued);
            verify(taskRepository, never()).save(success);
            verify(taskRepository, never()).save(failed);
            verify(taskRepository, never()).save(warned);
            verify(listener).onTaskStatusChanged(pending.getId(), jobId, "CANCELLED", null);
            verify(listener).onTaskStatusChanged(queued.getId(), jobId, "CANCELLED", null);
            verifyNoMoreInteractions(listener);
            assertThat(run.getStatus()).isEqualTo(PipelineRunStatus.FAILED);
            assertThat(success.getStatus()).isEqualTo("SUCCESS");
            assertThat(failed.getStatus()).isEqualTo("FAILED");
            assertThat(warned.getStatus()).isEqualTo("WARN");
        }

        @Test
        @DisplayName("存在 RUNNING 子项时整单拒绝，不做部分结束")
        void runningChildBlocksWholeOperation() {
            when(taskRepository.existsByRunIdAndStatus(runId, "RUNNING")).thenReturn(true);
            assertThatThrownBy(() -> service.terminateUnstartedTasks(runId, null))
                    .isInstanceOf(TaskTerminationRejectedException.class)
                    .hasMessageContaining("执行中");
            verify(taskRepository, never()).cancelUnstartedByRunId(any(), any());
            verify(taskRepository, never()).save(any());
            verifyNoInteractions(listener);
        }

        @Test
        @DisplayName("无未开始任务 → 幂等零命中")
        void nothingToTerminate() {
            when(taskRepository.existsByRunIdAndStatus(runId, "RUNNING")).thenReturn(false);
            when(taskRepository.findByRunIdAndStatusIn(eq(runId), anyList())).thenReturn(List.of());
            var result = service.terminateUnstartedTasks(runId, null);
            assertThat(result.isTransitioned()).isFalse();
            verify(taskRepository, never()).cancelUnstartedByRunId(any(), any());
        }
    }

    @Nested
    @DisplayName("回归：PENDING_ARBITRATION 运行取消时收敛未开始兄弟任务")
    class ArbitrationCancelGap {

        @Test
        @DisplayName("cancel() 同步收敛：裁决任务与 PENDING 兄弟都进入 CANCELLED")
        void arbitrationCancelConvergesUnstartedSiblings() {
            run.setStatus(PipelineRunStatus.PENDING_ARBITRATION);
            PipelineTask arb1 = task("PENDING_ARBITRATION");
            PipelineTask arb2 = task("PENDING_ARBITRATION");
            PipelineTask pending = task("PENDING");
            PipelineTask warned = task("WARN");
            when(taskRepository.lockByRunIdOrderById(runId))
                    .thenReturn(List.of(arb1, arb2, pending, warned));
            when(nodeLogRepository.existsByRunIdAndStatus(runId, "RUNNING")).thenReturn(false);
            when(taskRepository.findByRunIdAndStatusIn(eq(runId), anyList())).thenReturn(List.of(pending));
            when(taskRepository.cancelPendingArbitrationByRunId(eq(runId), any())).thenReturn(2);
            when(taskRepository.cancelUnstartedByRunId(eq(runId), any())).thenReturn(1);
            when(jobRepository.findById(jobId)).thenReturn(Optional.of(
                    PipelineJob.builder().id(jobId).status(PipelineTaskStatus.RUNNING.name()).build()));
            when(runRepository.findFirstByJobIdOrderByCreatedAtDesc(jobId)).thenReturn(Optional.of(run));

            var result = service.cancel(runId, "用户停止");

            assertThat(result.getStatus()).isEqualTo(PipelineRunStatus.CANCELLED);
            assertThat(run.getStatus()).isEqualTo(PipelineRunStatus.CANCELLED);
            verify(taskRepository).cancelPendingArbitrationByRunId(eq(runId), any());
            verify(taskRepository).cancelUnstartedByRunId(eq(runId), any());
            verify(listener).onTaskStatusChanged(pending.getId(), jobId, "CANCELLED", null);
            verify(listener).onTaskStatusChanged(arb1.getId(), jobId, "CANCELLED", null);
            verify(listener).onTaskStatusChanged(arb2.getId(), jobId, "CANCELLED", null);
            verify(listener, never()).onTaskStatusChanged(eq(warned.getId()), any(), any(), any());
        }
    }
}
