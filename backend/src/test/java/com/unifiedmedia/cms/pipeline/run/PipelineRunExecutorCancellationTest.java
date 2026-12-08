package com.unifiedmedia.cms.pipeline.run;

import com.unifiedmedia.cms.entity.PipelineRunStatus;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.core.task.TaskRejectedException;

import java.util.UUID;
import java.util.concurrent.CompletionException;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * DEV-06C.3 定向测试 — dispatch 拒绝与取消竞态、executeRun 兜底的取消优先语义
 * （场景 28-35）。
 * <p>
 * 核心断言：
 * <ul>
 *   <li>派发拒绝（TaskRejectedException）时 Run 已 CANCELLING/CANCELLED →
 *       取消收敛优先，绝不 markRunFailed / failDispatchedTask（不写 FAILED）；</li>
 *   <li>无取消时保持原有 FAILED 语义（回归保障）；</li>
 *   <li>executeRun 兜底：原因链携带取消（多层包装）或 DB 已取消 → 收敛而非 FAILED；</li>
 *   <li>LEGACY 2 参构造（guard 缺失）→ 取消感知降级，保持旧行为；</li>
 *   <li>收敛服务缺失 / 查询异常 → 降级不抛出、不把取消写成 FAILED。</li>
 * </ul>
 * 禁止 sleep：全部由 mock 精确控制。
 */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class PipelineRunExecutorCancellationTest {

    @Mock private PipelineRunExecutor.PipelineJobServiceGateway gateway;
    @Mock private PipelineRunService runService;
    @Mock private ObjectProvider<PipelineCancellationGuard> guardProvider;
    @Mock private ObjectProvider<PipelineRunCancellationService> serviceProvider;
    @Mock private PipelineCancellationGuard guard;
    @Mock private PipelineRunCancellationService cancellationService;

    private PipelineRunExecutor executor;

    private UUID runId;
    private UUID taskId;

    @BeforeEach
    void setUp() {
        executor = new PipelineRunExecutor(gateway, runService, guardProvider, serviceProvider);
        runId = UUID.randomUUID();
        taskId = UUID.randomUUID();

        lenient().when(guardProvider.getIfAvailable()).thenReturn(guard);
        lenient().when(serviceProvider.getIfAvailable()).thenReturn(cancellationService);
        lenient().when(guard.isCancellationRequested(any())).thenReturn(false);
        lenient().when(cancellationService.cancelCurrentExecution(any(), any(), any()))
                .thenReturn(new PipelineRunCancellationService.CancellationCompletion(
                        runId, PipelineRunStatus.CANCELLED, 0, 0, true, true));
        lenient().when(cancellationService.tryCompleteCancellation(any()))
                .thenReturn(new PipelineRunCancellationService.CancellationCompletion(
                        runId, PipelineRunStatus.CANCELLED, 0, 0, true, true));
    }

    private Runnable rejectedSubmission() {
        return () -> { throw new TaskRejectedException("pool saturated"); };
    }

    // ==================== 场景 28-30：dispatch 拒绝 × 取消竞态 ====================

    @Test
    @DisplayName("场景28：dispatch 拒绝 + Run CANCELLING → 取消收敛，绝不写 FAILED")
    void dispatchRejectedWhileCancellingConverges() {
        when(guard.isCancellationRequested(runId)).thenReturn(true);

        boolean submitted = executor.dispatch("retry", runId, taskId, rejectedSubmission());

        assertThat(submitted).isFalse();
        verify(cancellationService, times(1)).cancelCurrentExecution(runId, taskId, null);
        verify(runService, never()).markRunFailed(any(), anyString());
        verify(runService, never()).failDispatchedTask(any(), anyString(), anyString());
    }

    @Test
    @DisplayName("场景29：dispatch 拒绝 + 无取消 → 原有 FAILED 语义保持（markRunFailed + failDispatchedTask）")
    void dispatchRejectedWithoutCancelStillFails() {
        when(guard.isCancellationRequested(runId)).thenReturn(false);
        when(runService.taskExists(taskId)).thenReturn(true);

        boolean submitted = executor.dispatch("retry", runId, taskId, rejectedSubmission());

        assertThat(submitted).isFalse();
        verify(runService).markRunFailed(eq(runId), anyString());
        verify(runService).failDispatchedTask(eq(taskId), eq("retry"), anyString());
        verify(cancellationService, never()).cancelCurrentExecution(any(), any(), any());
    }

    @Test
    @DisplayName("场景30：start/continue（taskId=null）派发拒绝 + 取消中 → 只收敛 Run，不触碰 Task")
    void dispatchRejectedWithNullTaskIdConvergesRunOnly() {
        when(guard.isCancellationRequested(runId)).thenReturn(true);

        boolean submitted = executor.dispatch("start", runId, null, rejectedSubmission());

        assertThat(submitted).isFalse();
        verify(cancellationService, times(1)).cancelCurrentExecution(runId, null, null);
        verify(runService, never()).markRunFailed(any(), anyString());
        verify(runService, never()).failDispatchedTask(any(), anyString(), anyString());
    }

    // ==================== 场景 31-33：executeRun 兜底 ====================

    @Test
    @DisplayName("场景31：executeRun 异常原因链携带取消（多层包装）→ 收敛而非 FAILED")
    void executeRunWrappedCancellationConverges() {
        doThrow(new RuntimeException(new CompletionException(
                new PipelineCancellationException(runId, PipelineRunStatus.CANCELLING, "深层取消"))))
                .when(gateway).executeRun(runId);

        executor.executeRun(runId);

        verify(cancellationService, times(1)).cancelCurrentExecution(runId, null, null);
        verify(runService, never()).markRunFailed(any(), anyString());
    }

    @Test
    @DisplayName("场景32：executeRun 普通异常 + DB 已 CANCELLING → 取消优先（重查 DB），不写 FAILED")
    void executeRunCancellingDetectedViaDbWins() {
        doThrow(new RuntimeException("node boom")).when(gateway).executeRun(runId);
        when(guard.isCancellationRequested(runId)).thenReturn(true);

        executor.executeRun(runId);

        verify(cancellationService, times(1)).cancelCurrentExecution(runId, null, null);
        verify(runService, never()).markRunFailed(any(), anyString());
    }

    @Test
    @DisplayName("场景33：executeRun 普通异常 + 无取消 → 原有 markRunFailed 兜底保持")
    void executeRunPlainFailureStillFails() {
        doThrow(new RuntimeException("boom")).when(gateway).executeRun(runId);
        when(guard.isCancellationRequested(runId)).thenReturn(false);

        executor.executeRun(runId);

        verify(runService).markRunFailed(eq(runId), anyString());
        verify(cancellationService, never()).cancelCurrentExecution(any(), any(), any());
    }

    // ==================== 场景 34-35：LEGACY 降级与降级安全 ====================

    @Test
    @DisplayName("场景34：LEGACY 2 参构造（无 guard）→ 派发拒绝保持 FAILED 语义（取消感知降级）")
    void legacyConstructorDegradesToFailedSemantics() {
        PipelineRunExecutor legacy = new PipelineRunExecutor(gateway, runService);
        when(runService.taskExists(taskId)).thenReturn(true);

        boolean submitted = legacy.dispatch("retry", runId, taskId, rejectedSubmission());

        assertThat(submitted).isFalse();
        verify(runService).markRunFailed(eq(runId), anyString());
        verify(runService).failDispatchedTask(eq(taskId), eq("retry"), anyString());
        verify(cancellationService, never()).cancelCurrentExecution(any(), any(), any());
    }

    @Test
    @DisplayName("场景35：收敛服务不可用 → 降级不抛出、不把取消写成 FAILED（仅记录）")
    void convergenceServiceUnavailableDegradesSafely() {
        when(serviceProvider.getIfAvailable()).thenReturn(null);
        when(guard.isCancellationRequested(runId)).thenReturn(true);

        assertThatCode(() -> {
            boolean submitted = executor.dispatch("retry", runId, taskId, rejectedSubmission());
            assertThat(submitted).isFalse();
        }).doesNotThrowAnyException();

        verify(runService, never()).markRunFailed(any(), anyString());
    }

    @Test
    @DisplayName("场景35b：取消权威查询异常 → isCancelling 降级为 false，不假装取消")
    void guardQueryFailureDegradesToNoCancel() {
        when(guard.isCancellationRequested(runId)).thenThrow(new IllegalStateException("db down"));
        when(runService.taskExists(taskId)).thenReturn(true);

        boolean submitted = executor.dispatch("retry", runId, taskId, rejectedSubmission());

        assertThat(submitted).isFalse();
        verify(runService).markRunFailed(eq(runId), anyString());
        verify(cancellationService, never()).cancelCurrentExecution(any(), any(), any());
    }

    @Test
    @DisplayName("场景28b：正常派发成功 → 返回 true，无任何失败/收敛副作用")
    void dispatchSuccessReturnsTrueWithoutSideEffects() {
        when(guard.isCancellationRequested(runId)).thenReturn(false);

        boolean submitted = executor.dispatch("start", runId, null, () -> { });

        assertThat(submitted).isTrue();
        verify(runService, never()).markRunFailed(any(), anyString());
        verify(cancellationService, never()).cancelCurrentExecution(any(), any(), any());
    }
}
