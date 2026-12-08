package com.unifiedmedia.cms.pipeline.run;

import com.unifiedmedia.cms.controller.PipelineRunController;
import com.unifiedmedia.cms.controller.PipelineTaskController;
import com.unifiedmedia.cms.entity.PipelineRunStatus;
import com.unifiedmedia.cms.service.PipelineJobService;
import com.unifiedmedia.cms.service.PipelineNodeRetryQueryService;
import com.unifiedmedia.cms.service.PipelineTaskService;
import com.unifiedmedia.cms.service.RecordReprocessingService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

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
 * 删除入口"结束未执行任务"两个 HTTP 端点的契约测试（MockMvc standalone）。
 * 领域状态机/事务语义由 {@link TaskTerminationServiceTest} 覆盖，这里只锁：
 * 路由可达、reason 透传、200 响应字段、409 TASK_NOT_TERMINABLE / 404 映射、
 * 错误体不含 Java 类名/堆栈。
 */
class TaskTerminationControllerTest {

    private PipelineRunCancellationService cancellationService;
    private MockMvc runMvc;
    private MockMvc taskMvc;

    private final UUID runId = UUID.randomUUID();
    private final UUID taskId = UUID.randomUUID();

    @BeforeEach
    void setUp() {
        cancellationService = Mockito.mock(PipelineRunCancellationService.class);
        PipelineRunService runService = Mockito.mock(PipelineRunService.class);
        PipelineTaskService taskService = Mockito.mock(PipelineTaskService.class);
        runMvc = MockMvcBuilders.standaloneSetup(
                        new PipelineRunController(runService, taskService, cancellationService))
                .build();

        taskMvc = MockMvcBuilders.standaloneSetup(new PipelineTaskController(
                Mockito.mock(PipelineTaskService.class),
                Mockito.mock(PipelineJobService.class),
                runService,
                Mockito.mock(PipelineRunExecutor.class),
                cancellationService,
                Mockito.mock(PipelineNodeRetryQueryService.class),
                Mockito.mock(RecordReprocessingService.class)))
                .build();
    }

    private PipelineRunCancellationService.TaskTerminationResult result(
            PipelineRunStatus status, int count, boolean transitioned, String message) {
        return new PipelineRunCancellationService.TaskTerminationResult(
                runId, status, count, transitioned, message);
    }

    // ==================== Run 级：POST /runs/{runId}/terminate-unstarted ====================

    @Test
    @DisplayName("Run 级结束：无请求体 → 200，5 个稳定字段，reason=null 透传领域服务")
    void runLevelNoBody() throws Exception {
        when(cancellationService.terminateUnstartedTasks(eq(runId), any()))
                .thenReturn(result(PipelineRunStatus.FAILED, 1, true, "默认原因"));

        runMvc.perform(post("/api/pipeline/runs/{runId}/terminate-unstarted", runId))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.runId").value(runId.toString()))
                .andExpect(jsonPath("$.runStatus").value("FAILED"))
                .andExpect(jsonPath("$.cancelledTaskCount").value(1))
                .andExpect(jsonPath("$.transitioned").value(true))
                .andExpect(jsonPath("$.message").value("默认原因"));

        verify(cancellationService).terminateUnstartedTasks(eq(runId), eq(null));
    }

    @Test
    @DisplayName("Run 级结束：reason 原样透传；幂等零命中 transitioned=false 仍为 200")
    void runLevelReasonPassThroughAndIdempotent() throws Exception {
        when(cancellationService.terminateUnstartedTasks(eq(runId), any()))
                .thenReturn(result(PipelineRunStatus.FAILED, 0, false, "无未执行任务"));

        runMvc.perform(post("/api/pipeline/runs/{runId}/terminate-unstarted", runId)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"reason\":\"删除前结束\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.transitioned").value(false))
                .andExpect(jsonPath("$.cancelledTaskCount").value(0));

        verify(cancellationService).terminateUnstartedTasks(eq(runId), eq("删除前结束"));
    }

    @Test
    @DisplayName("Run 级结束：活跃/待裁决守卫拒绝 → 409 code=TASK_NOT_TERMINABLE，含可读 message")
    void runLevelGuardConflict() throws Exception {
        when(cancellationService.terminateUnstartedTasks(eq(runId), any()))
                .thenThrow(new TaskTerminationRejectedException("运行待人工裁决，请使用取消运行功能结束整次处理"));

        runMvc.perform(post("/api/pipeline/runs/{runId}/terminate-unstarted", runId))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("TASK_NOT_TERMINABLE"))
                .andExpect(jsonPath("$.message").isNotEmpty());
    }

    @Test
    @DisplayName("Run 级结束：Run 不存在 → 404")
    void runLevelNotFound() throws Exception {
        when(cancellationService.terminateUnstartedTasks(eq(runId), any()))
                .thenThrow(new RunNotFoundException("Run not found: " + runId));

        runMvc.perform(post("/api/pipeline/runs/{runId}/terminate-unstarted", runId))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.message").isNotEmpty());
    }

    // ==================== Task 级：POST /tasks/{taskId}/terminate ====================

    @Test
    @DisplayName("Task 级结束：200 返回所属 Run 状态与命中数，reason 透传")
    void taskLevelSuccess() throws Exception {
        when(cancellationService.terminateUnstartedTask(eq(taskId), any()))
                .thenReturn(new PipelineRunCancellationService.TaskTerminationResult(
                        runId, PipelineRunStatus.FAILED, 1, true, "删除前结束"));

        taskMvc.perform(post("/api/pipeline/tasks/{taskId}/terminate", taskId)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"reason\":\"删除前结束\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.runId").value(runId.toString()))
                .andExpect(jsonPath("$.runStatus").value("FAILED"))
                .andExpect(jsonPath("$.cancelledTaskCount").value(1))
                .andExpect(jsonPath("$.transitioned").value(true));

        verify(cancellationService).terminateUnstartedTask(eq(taskId), eq("删除前结束"));
    }

    @Test
    @DisplayName("Task 级结束：RUNNING 活动执行保护 → 409 TASK_NOT_TERMINABLE")
    void taskLevelRunningConflict() throws Exception {
        when(cancellationService.terminateUnstartedTask(eq(taskId), any()))
                .thenThrow(new TaskTerminationRejectedException("任务正在执行，不能结束；请先取消运行"));

        taskMvc.perform(post("/api/pipeline/tasks/{taskId}/terminate", taskId))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("TASK_NOT_TERMINABLE"))
                .andExpect(jsonPath("$.message").value(org.hamcrest.Matchers.containsString("执行")));
    }

    @Test
    @DisplayName("Task 级结束：任务不存在 → 404，错误体无类名泄漏")
    void taskLevelNotFound() throws Exception {
        when(cancellationService.terminateUnstartedTask(eq(taskId), any()))
                .thenThrow(new RunNotFoundException("Task not found: " + taskId));

        String body = taskMvc.perform(post("/api/pipeline/tasks/{taskId}/terminate", taskId))
                .andExpect(status().isNotFound())
                .andReturn().getResponse().getContentAsString(java.nio.charset.StandardCharsets.UTF_8);

        org.assertj.core.api.Assertions.assertThat(body)
                .contains("\"message\"")
                .doesNotContain("Exception").doesNotContain("java.");
        verify(cancellationService, never()).terminateUnstartedTasks(any(), any());
    }
}
