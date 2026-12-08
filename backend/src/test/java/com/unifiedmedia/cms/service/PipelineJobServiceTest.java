package com.unifiedmedia.cms.service;

import com.unifiedmedia.cms.entity.PipelineJob;
import com.unifiedmedia.cms.entity.PipelineRun;
import com.unifiedmedia.cms.entity.PipelineRunStatus;
import com.unifiedmedia.cms.dto.PipelineJobResponse;
import com.unifiedmedia.cms.pipeline.engine.JobSourceScanner;
import com.unifiedmedia.cms.pipeline.run.PipelineRunService;
import com.unifiedmedia.cms.repository.AssetFileRepository;
import com.unifiedmedia.cms.repository.PipelineJobRepository;
import com.unifiedmedia.cms.repository.PipelineRunRepository;
import com.unifiedmedia.cms.repository.PipelineTaskNodeLogRepository;
import com.unifiedmedia.cms.repository.PipelineTaskRepository;
import com.unifiedmedia.cms.repository.StorageNodeRepository;
import com.unifiedmedia.cms.repository.StorageRoutingRepository;
import com.unifiedmedia.cms.repository.TemplateRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.List;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * DEV-06B.1（场景14）：worker 侧执行权领取语义 —
 * 取消/终态 Run 的迟到 worker 必须静默退出，不做图解析、源扫描、
 * 节点工作，也不得把取消态误判为 FAILED。
 */
@ExtendWith(MockitoExtension.class)
class PipelineJobServiceTest {
    @Test void stopRequestsRealRunCancellationWithoutFakingJobFailure() {
        when(runRepository.lockJobForUpdate(jobId)).thenReturn(Optional.of(jobId));
        var current=runWithStatus(PipelineRunStatus.RUNNING);
        when(runRepository.findFirstByJobIdOrderByCreatedAtDesc(jobId)).thenReturn(Optional.of(current));
        var result=com.unifiedmedia.cms.pipeline.run.PipelineRunCancellationService.CancellationResult.builder()
                .jobId(jobId).runId(runId).status(PipelineRunStatus.CANCELLING).build();
        when(cancellationService.cancel(eq(runId),anyString())).thenReturn(result);
        assertThat(jobService.stopJob(jobId)).isSameAs(result);
        verify(cancellationService).cancel(eq(runId),anyString());
        verify(jobRepository,never()).save(any());
    }

    @Test void stopWithoutRunNeverWritesDisplayStatus() {
        when(runRepository.lockJobForUpdate(jobId)).thenReturn(Optional.of(jobId));
        when(runRepository.findFirstByJobIdOrderByCreatedAtDesc(jobId)).thenReturn(Optional.empty());
        assertThatThrownBy(()->jobService.stopJob(jobId)).isInstanceOf(IllegalStateException.class);
        verify(cancellationService,never()).cancel(any(),any());verify(jobRepository,never()).save(any());
    }

    @Test
    void pendingBadgeCountsUseTheSameStatesAsAttentionFilter() {
        when(jobRepository.countByStatus("FAILED")).thenReturn(2L);
        when(jobRepository.countByStatusIn(List.of("PENDING", "QUEUED"))).thenReturn(3L);
        assertThat(jobService.getPendingCount()).containsEntry("total", 5L);
        verify(jobRepository).countByStatusIn(List.of("PENDING", "QUEUED"));
    }

    @Mock private PipelineJobRepository jobRepository;
    @Mock private PipelineTaskRepository taskRepository;
    @Mock private PipelineRunRepository runRepository;
    @Mock private PipelineTaskNodeLogRepository taskNodeLogRepository;
    @Mock private JobSourceScanner sourceScanner;
    @Mock private StorageNodeRepository storageNodeRepository;
    @Mock private StorageRoutingRepository storageRoutingRepository;
    @Mock private AssetFileRepository assetFileRepository;
    @Mock private com.unifiedmedia.cms.security.SensitiveConfigSanitizer sensitiveSanitizer;
    @Mock private com.unifiedmedia.cms.pipeline.run.PipelineRunCancellationService cancellationService;

    private PipelineRunService runService;
    private PipelineJobService jobService;

    private UUID jobId;
    private UUID runId;
    private PipelineJob job;

    @BeforeEach
    void setUp() {
        runService = new PipelineRunService(
                runRepository,
                jobRepository,
                taskRepository,
                List.of(),
                new com.unifiedmedia.cms.security.SensitiveConfigSanitizer(org.mockito.Mockito.mock(com.unifiedmedia.cms.plugin.PluginConfigurationSchemas.class)), new com.unifiedmedia.cms.plugin.PluginRuntimeGate());
        jobService = new PipelineJobService(
                jobRepository,
                taskRepository,
                runRepository,
                runService,
                taskNodeLogRepository,
                List.of(),
                Runnable::run,
                sourceScanner,
                storageNodeRepository,
                mock(com.unifiedmedia.cms.pipeline.run.PipelineCancellationGuard.class),
                cancellationService,
                sensitiveSanitizer,
                mock(com.unifiedmedia.cms.content.TaskImageStagingService.class),new com.unifiedmedia.cms.plugin.PluginRuntimeGate(),
                mock(com.unifiedmedia.cms.library.service.LibraryScanService.class),
                mock(com.unifiedmedia.cms.library.service.LibraryScanRunExecution.class));

        jobId = UUID.randomUUID();
        runId = UUID.randomUUID();
        job = PipelineJob.builder().id(jobId).name("j").status("RUNNING").build();
        lenient().when(jobRepository.findById(jobId)).thenReturn(Optional.of(job));
        lenient().when(cancellationService.tryCompleteCancellation(any()))
                .thenAnswer(invocation -> new com.unifiedmedia.cms.pipeline.run.PipelineRunCancellationService.CancellationCompletion(
                        invocation.getArgument(0), null, 0, 0, false, false));
    }

    private PipelineRun runWithStatus(PipelineRunStatus status) {
        return PipelineRun.builder().id(runId).jobId(jobId).status(status).build();
    }

    @Test
    void fixedOperationPersistsWithoutGraphAndDoesNotExposePrivatePlan() {
        UUID storage=UUID.randomUUID();
        var conversion=new com.unifiedmedia.cms.product.BookConversionWorkflow.Plan("converter","1","EPUB",Map.of(),storage,"/output","book.epub");
        var operation=new com.unifiedmedia.cms.product.BookOperationPlan(UUID.randomUUID(),UUID.randomUUID(),conversion,null);
        when(jobRepository.save(any(PipelineJob.class))).thenAnswer(call->{PipelineJob job=call.getArgument(0);job.setId(UUID.randomUUID());return job;});
        var response=jobService.submitBookOperation("转换",storage,"/managed/body",Map.of(),operation);
        var captor=org.mockito.ArgumentCaptor.forClass(PipelineJob.class);verify(jobRepository).save(captor.capture());
        assertThat(captor.getValue().getGraphDefinition()).isNull();
        assertThat(captor.getValue().getBookOperation()).containsKey("conversion");
        assertThat(java.util.Arrays.stream(response.getClass().getRecordComponents()).map(java.lang.reflect.RecordComponent::getName))
                .doesNotContain("graphDefinition", "bookOperation", "bookRequest");
    }

    @Test
    void fixedOperationRejectsMissingPlanBeforePersistence() {
        assertThatThrownBy(()->jobService.submitBookOperation("转换",UUID.randomUUID(),"/input",Map.of(),null))
                .isInstanceOf(NullPointerException.class);
        verify(jobRepository,never()).save(any());
    }

    @Test
    @DisplayName("Job 详情脱敏用户配置且不读取退役图")
    void getJobSanitizesAllConfigurationMaps() {
        Map<String, Object> rawGraph = new LinkedHashMap<>(Map.of(
                "schemaVersion", 2, "nodes", List.of(
                        Map.of("id", "n1", "typeId", "SomeNode", "config", Map.of("cookie", "raw-cookie"))),
                "edges", List.of()));
        Map<String, Object> rawTrigger = Map.of("accessToken", "raw-trigger-token");
        Map<String, Object> rawConfigs = Map.of("apiKey", "raw-api-key");
        Map<String, Object> safeTrigger = Map.of("accessToken", "******");
        Map<String, Object> safeConfigs = Map.of("apiKey", "******");
        job.setGraphDefinition(rawGraph);
        job.setTriggerConfig(rawTrigger);
        job.setJobConfigs(rawConfigs);
        when(sensitiveSanitizer.sanitize(rawTrigger)).thenReturn(safeTrigger);
        when(sensitiveSanitizer.sanitize(rawConfigs)).thenReturn(safeConfigs);

        PipelineJobResponse response = jobService.getJob(jobId).orElseThrow();

        verify(sensitiveSanitizer,never()).sanitizeGraph(any());
        assertThat(java.util.Arrays.stream(response.getClass().getRecordComponents()).map(java.lang.reflect.RecordComponent::getName))
                .doesNotContain("graphDefinition");
        assertThat(response.triggerConfig()).isSameAs(safeTrigger);
        assertThat(response.jobConfigs()).isSameAs(safeConfigs);
        assertThat(response.toString()).doesNotContain("raw-cookie", "raw-trigger-token", "raw-api-key");
    }

    @Test
    @DisplayName("场景14：已 CANCELLED 的 Run — 迟到 worker 静默退出，无任何节点工作/FAILED 误判")
    void cancelledRunWorkerExitsSilently() {
        when(runRepository.findById(runId)).thenReturn(Optional.of(runWithStatus(PipelineRunStatus.CANCELLED)));
        when(runRepository.claimForExecution(eq(runId), any(), any())).thenReturn(0);

        jobService.executeRun(runId);

        // 不做图解析 / 源扫描 / 文件任务生命周期 / Task 写入
        verify(sourceScanner, never()).scanFiles(any(), anyString());
        verify(taskRepository, never()).save(any());
        // 不把取消态误判为 FAILED
        verify(runRepository, never()).save(any());
        assertThat(job.getStatus()).isEqualTo("RUNNING");
    }

    @Test
    @DisplayName("场景14：已 CANCELLING 的 Run — worker 退出且不把取消态写成 FAILED")
    void cancellingRunWorkerExitsSilently() {
        when(runRepository.findById(runId)).thenReturn(Optional.of(runWithStatus(PipelineRunStatus.CANCELLING)));
        when(runRepository.claimForExecution(eq(runId), any(), any())).thenReturn(0);

        jobService.executeRun(runId);

        verify(runRepository, never()).save(any());
        assertThat(job.getStatus()).isEqualTo("RUNNING");
    }

    @Test
    @DisplayName("领取成功的 Run 正常进入执行（计划解析被调用），异常由统一边界终结为 FAILED")
    void claimedRunProceedsIntoExecution() {
        // 领取前/领取后重读均返回 RUNNING（continue 重入语义）
        when(runRepository.findById(runId)).thenReturn(Optional.of(runWithStatus(PipelineRunStatus.RUNNING)));
        when(runRepository.claimForExecution(eq(runId), any(), any())).thenReturn(1);
        // 非法编译计划快照 → 计划解析边界抛出（fail closed）
        PipelineRun running = runWithStatus(PipelineRunStatus.RUNNING);
        running.setCompiledPlanSnapshot(Map.of("schemaVersion", 2, "planVersion", 1,
                "topoOrder", List.of("n1"), "nodes", List.of(), "edges", List.of()));
        when(runRepository.findById(runId)).thenReturn(Optional.of(running));
        // markRunFailed 锁序协议（DEV-06B.1A：findJobIdById 标量预读 → Job→Run 行锁 → 锁内标量状态决策）
        when(runRepository.findJobIdById(runId)).thenReturn(Optional.of(jobId));
        when(runRepository.lockJobForUpdate(jobId)).thenReturn(Optional.of(jobId));
        when(runRepository.lockById(runId)).thenReturn(Optional.of(running));
        when(runRepository.findStatusById(runId)).thenReturn(Optional.of(PipelineRunStatus.RUNNING));

        jobService.executeRun(runId);

        // 统一失败边界把 Run 终结为 FAILED（绝不留下 RUNNING Run）
        verify(runRepository).save(org.mockito.ArgumentMatchers.argThat(r ->
                r != null && r.getStatus() == PipelineRunStatus.FAILED
                        && r.getErrorMessage() != null));
    }

}
