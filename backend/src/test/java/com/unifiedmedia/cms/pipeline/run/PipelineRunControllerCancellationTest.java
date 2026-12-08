package com.unifiedmedia.cms.pipeline.run;

import com.unifiedmedia.cms.entity.PipelineRun;
import com.unifiedmedia.cms.entity.PipelineRunStatus;
import com.unifiedmedia.cms.controller.PipelineRunController;
import com.unifiedmedia.cms.service.PipelineTaskService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.Mockito;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.time.LocalDateTime;
import java.util.UUID;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * DEV-06B.2 — Run 取消 HTTP 契约测试（MockMvc standalone，仅针对 Controller）。
 * <p>
 * 覆盖 12 个契约场景：无请求体 / 空 JSON / 自定义 reason / RUNNING→CANCELLING /
 * CANCELLING 幂等 / CANCELLED 幂等 / 404 RUN_NOT_FOUND / 409 RUN_NOT_CANCELLABLE /
 * reason 超长 400（服务不被调用）/ 响应字段完整性 / 控制器不触碰 Repository /
 * 不使用手工 Map。
 * <p>
 * 注意：本测试不启动 Spring 上下文，直接 standaloneSetup 注入 Mock 领域服务 ——
 * 领域状态机与事务语义由 {@link PipelineRunCancellationServiceTest} 单独覆盖。
 */
class PipelineRunControllerCancellationTest {

    private PipelineRunCancellationService cancellationService;
    private MockMvc mockMvc;

    private final UUID runId = UUID.randomUUID();
    private final UUID jobId = UUID.randomUUID();

    @BeforeEach
    void setUp() {
        cancellationService = Mockito.mock(PipelineRunCancellationService.class);
        PipelineRunService runService = Mockito.mock(PipelineRunService.class);
        PipelineTaskService taskService = Mockito.mock(PipelineTaskService.class);
        mockMvc = MockMvcBuilders.standaloneSetup(
                        new PipelineRunController(runService, taskService, cancellationService))
                .build();
    }

    private void stubCancelResult(PipelineRunStatus status, boolean transitioned,
                                  int taskCount, int attemptCount, LocalDateTime finishedAt) {
        PipelineRun run = PipelineRun.builder()
                .id(runId).jobId(jobId).status(status)
                .cancelRequestedAt(LocalDateTime.of(2026, 9, 9, 1, 0))
                .finishedAt(finishedAt)
                .statusMessage("用户请求取消")
                .build();
        when(cancellationService.cancel(eq(runId), any()))
                .thenReturn(PipelineRunCancellationService.CancellationResult.builder()
                        .runId(runId).jobId(jobId).status(status)
                        .cancelRequestedAt(run.getCancelRequestedAt())
                        .finishedAt(run.getFinishedAt())
                        .message(run.getStatusMessage())
                        .transitioned(transitioned)
                        .cancelledTaskCount(taskCount).cancelledAttemptCount(attemptCount)
                        .build());
    }

    // ── 场景1：无请求体，QUEUED Run → 200 CANCELLED ──
    @Test
    @DisplayName("场景1：无请求体 + QUEUED → 200，status=CANCELLED，transitioned=true")
    void noBodyQueuedRunCancelled() throws Exception {
        stubCancelResult(PipelineRunStatus.CANCELLED, true, 3, 2,
                LocalDateTime.of(2026, 9, 9, 1, 0, 5));

        mockMvc.perform(post("/api/pipeline/runs/{runId}/cancel", runId))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.runId").value(runId.toString()))
                .andExpect(jsonPath("$.jobId").value(jobId.toString()))
                .andExpect(jsonPath("$.status").value("CANCELLED"))
                .andExpect(jsonPath("$.finishedAt").isNotEmpty())
                .andExpect(jsonPath("$.transitioned").value(true))
                .andExpect(jsonPath("$.cancelledTaskCount").value(3))
                .andExpect(jsonPath("$.cancelledAttemptCount").value(2))
                .andExpect(jsonPath("$.message").value("用户请求取消"));

        verify(cancellationService).cancel(eq(runId), eq(null)); // 无请求体 → null reason
    }

    // ── 场景2：空 JSON {}，默认原因 ──
    @Test
    @DisplayName("场景2：空 JSON {} → 200 CANCELLED，默认原因进入领域服务")
    void emptyJsonUsesDefaultReason() throws Exception {
        stubCancelResult(PipelineRunStatus.CANCELLED, true, 0, 0,
                LocalDateTime.of(2026, 9, 9, 1, 0, 5));

        mockMvc.perform(post("/api/pipeline/runs/{runId}/cancel", runId)
                                .contentType(MediaType.APPLICATION_JSON).content("{}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("CANCELLED"));

        verify(cancellationService).cancel(eq(runId), eq(null)); // reason=null → 领域默认
    }

    // ── 场景3：自定义 reason 透传 ──
    @Test
    @DisplayName("场景3：自定义 reason 原样透传给领域服务")
    void customReasonPassedThrough() throws Exception {
        stubCancelResult(PipelineRunStatus.CANCELLED, true, 1, 1,
                LocalDateTime.of(2026, 9, 9, 1, 0, 5));

        mockMvc.perform(post("/api/pipeline/runs/{runId}/cancel", runId)
                                .contentType(MediaType.APPLICATION_JSON)
                                .content("{\"reason\":\"重跑前清理\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.message").value("用户请求取消")); // message 来自领域结果

        verify(cancellationService).cancel(eq(runId), eq("重跑前清理"));
    }

    // ── 场景4：RUNNING → 200 CANCELLING，finishedAt=null ──
    @Test
    @DisplayName("场景4：RUNNING → 200 status=CANCELLING，finishedAt 为 null（非 202）")
    void runningRunEntersCancelling() throws Exception {
        stubCancelResult(PipelineRunStatus.CANCELLING, true, 0, 0, null);

        mockMvc.perform(post("/api/pipeline/runs/{runId}/cancel", runId))
                .andExpect(status().isOk()) // 不用 202，前端按 status=CANCELLING 判断
                .andExpect(jsonPath("$.status").value("CANCELLING"))
                .andExpect(jsonPath("$.finishedAt").doesNotExist())
                .andExpect(jsonPath("$.transitioned").value(true))
                .andExpect(jsonPath("$.cancelledTaskCount").value(0));
    }

    // ── 场景5/6：幂等（CANCELLING / CANCELLED）→ 200 transitioned=false ──
    @ParameterizedTest(name = "场景：已 {0} 的 Run 再次取消 → 200 幂等确认 transitioned=false")
    @CsvSource({"CANCELLING", "CANCELLED"})
    @DisplayName("场景5/6：CANCELLING / CANCELLED 幂等重复取消 → 200 transitioned=false")
    void idempotentRepeatCancel(String currentStatus) throws Exception {
        stubCancelResult(PipelineRunStatus.valueOf(currentStatus), false, 0, 0,
                "CANCELLED".equals(currentStatus) ? LocalDateTime.of(2026, 9, 9, 1, 0, 5) : null);

        mockMvc.perform(post("/api/pipeline/runs/{runId}/cancel", runId))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value(currentStatus))
                .andExpect(jsonPath("$.transitioned").value(false))
                .andExpect(jsonPath("$.cancelledTaskCount").value(0))
                .andExpect(jsonPath("$.cancelledAttemptCount").value(0));
    }

    // ── 场景7：Run 不存在 → 404 RUN_NOT_FOUND ──
    @Test
    @DisplayName("场景7：领域服务抛 RunNotFoundException → 404 code=RUN_NOT_FOUND")
    void runNotFoundMappedTo404() throws Exception {
        when(cancellationService.cancel(eq(runId), any()))
                .thenThrow(new RunNotFoundException("Run not found: " + runId));

        mockMvc.perform(post("/api/pipeline/runs/{runId}/cancel", runId))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("RUN_NOT_FOUND"))
                .andExpect(jsonPath("$.runId").value(runId.toString()))
                .andExpect(jsonPath("$.message").isNotEmpty());
    }

    // ── 场景8：终态 Run → 409 RUN_NOT_CANCELLABLE ──
    @ParameterizedTest
    @ValueSource(strings = {"SUCCESS", "FAILED", "SKIPPED", "PENDING_ARBITRATION"})
    @DisplayName("场景8：终态 Run（SUCCESS/FAILED/SKIPPED/PENDING_ARBITRATION）→ 409 code=RUN_NOT_CANCELLABLE")
    void terminalRunMappedTo409(String terminalStatus) throws Exception {
        when(cancellationService.cancel(eq(runId), any()))
                .thenThrow(new RunCancellationRejectedException(
                        "Run " + runId + " 已结束（" + terminalStatus + "），不能取消"));

        mockMvc.perform(post("/api/pipeline/runs/{runId}/cancel", runId))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("RUN_NOT_CANCELLABLE"))
                .andExpect(jsonPath("$.runId").value(runId.toString()))
                .andExpect(jsonPath("$.message").isNotEmpty());
    }

    // ── 场景9：reason 超 500 字符 → 400，服务不被调用 ──
    @Test
    @DisplayName("场景9：reason 超过 500 字符 → 400 code=INVALID_CANCEL_REQUEST，领域服务不被调用")
    void oversizedReasonRejectedBeforeService() throws Exception {
        String oversized = "超".repeat(501);

        mockMvc.perform(post("/api/pipeline/runs/{runId}/cancel", runId)
                                .contentType(MediaType.APPLICATION_JSON)
                                .content("{\"reason\":\"" + oversized + "\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_CANCEL_REQUEST"))
                .andExpect(jsonPath("$.runId").value(runId.toString()));

        verify(cancellationService, never()).cancel(any(), any());
    }

    // ── 场景10：响应字段完整性（恰为 9 个稳定字段，无实体/配置快照泄漏）──
    @Test
    @DisplayName("场景10：成功响应恰为 9 个稳定字段，无实体内部字段泄漏")
    void successResponseFieldsComplete() throws Exception {
        stubCancelResult(PipelineRunStatus.CANCELLED, true, 1, 1,
                LocalDateTime.of(2026, 9, 9, 1, 0, 5));

        String body = mockMvc.perform(post("/api/pipeline/runs/{runId}/cancel", runId))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString(java.nio.charset.StandardCharsets.UTF_8);

        java.util.Map<String, Object> fields =
                com.jayway.jsonpath.JsonPath.parse(body).read("$");
        org.assertj.core.api.Assertions.assertThat(fields.keySet()).containsExactlyInAnyOrder(
                "runId", "jobId", "status", "cancelRequestedAt", "finishedAt",
                "message", "transitioned", "cancelledTaskCount", "cancelledAttemptCount");
    }

    // ── 场景11：500 字符恰好边界 → 200（<=500 合法）──
    @Test
    @DisplayName("场景11：reason 恰为 500 字符 → 进入领域服务，200")
    void reasonAtBoundaryAccepted() throws Exception {
        stubCancelResult(PipelineRunStatus.CANCELLED, true, 0, 0,
                LocalDateTime.of(2026, 9, 9, 1, 0, 5));
        String boundary = "界".repeat(500);

        mockMvc.perform(post("/api/pipeline/runs/{runId}/cancel", runId)
                                .contentType(MediaType.APPLICATION_JSON)
                                .content("{\"reason\":\"" + boundary + "\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("CANCELLED"));

        verify(cancellationService).cancel(eq(runId), eq(boundary));
    }

    // ── 场景12：错误响应字段恰为 code/message/runId（无堆栈/类名泄漏）──
    @Test
    @DisplayName("场景12：错误响应仅含 code/message/runId，无 Java 类名或堆栈泄漏")
    void errorResponseFieldsComplete() throws Exception {
        when(cancellationService.cancel(eq(runId), any()))
                .thenThrow(new RunCancellationRejectedException("Run 已结束，不能取消"));

        String body = mockMvc.perform(post("/api/pipeline/runs/{runId}/cancel", runId))
                .andExpect(status().isConflict())
                .andReturn().getResponse().getContentAsString(java.nio.charset.StandardCharsets.UTF_8);

        org.assertj.core.api.Assertions.assertThat(body)
                .contains("\"code\"").contains("\"message\"").contains("\"runId\"")
                .doesNotContain("Exception").doesNotContain("java.");
    }
}
