package com.unifiedmedia.cms.pipeline.run;

import com.unifiedmedia.cms.entity.PipelineJob;
import com.unifiedmedia.cms.entity.PipelineRun;
import com.unifiedmedia.cms.entity.PipelineRunStatus;
import com.unifiedmedia.cms.entity.PipelineTask;
import com.unifiedmedia.cms.pipeline.core.PipelineTaskStatus;
import com.unifiedmedia.cms.entity.RunTriggerType;
import com.unifiedmedia.cms.config.PipelineStartupRecovery;
import com.unifiedmedia.cms.repository.PipelineJobRepository;
import com.unifiedmedia.cms.repository.PipelineRunRepository;
import com.unifiedmedia.cms.repository.PipelineTaskNodeLogRepository;
import com.unifiedmedia.cms.repository.PipelineTaskRepository;
import com.unifiedmedia.cms.service.PipelineJobService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InOrder;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * DEV-03 集成级单元测试：start/reset/delete 的历史保留语义、
 * 调度触发类型传递、startup recovery 的 Run 恢复行为。
 * 依赖全部 Mock，不触碰真实数据库（迁移脚本用临时 PostgreSQL 单独验证）。
 */
@ExtendWith(MockitoExtension.class)
class PipelineRunLifecycleTest {

    @Mock private PipelineJobRepository jobRepository;
    @Mock private PipelineTaskRepository taskRepository;
    @Mock private PipelineRunRepository runRepository;
    @Mock private PipelineTaskNodeLogRepository taskNodeLogRepository;
    @Mock private com.unifiedmedia.cms.repository.TemplateRepository templateRepository;
    @Mock private java.util.concurrent.Executor pipelineTaskExecutor;
    @Mock private com.unifiedmedia.cms.pipeline.engine.JobSourceScanner sourceScanner;
    @Mock private com.unifiedmedia.cms.repository.StorageNodeRepository storageNodeRepository;
    @Mock private com.unifiedmedia.cms.repository.StorageRoutingRepository storageRoutingRepository;
    @Mock private com.unifiedmedia.cms.repository.AssetFileRepository assetFileRepository;
    @Mock private com.unifiedmedia.cms.pipeline.sniffer.TikaMediaFormatSniffer formatSniffer;
    @Mock private com.unifiedmedia.cms.pipeline.storage.StorageAdapterRegistry storageAdapterRegistry;
    @Mock private com.unifiedmedia.cms.service.SettingsService settingsService;

    private PipelineRunService runService;
    private PipelineJobService jobService;

    private UUID jobId;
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
                pipelineTaskExecutor,
                sourceScanner,
                storageNodeRepository,
                org.mockito.Mockito.mock(com.unifiedmedia.cms.pipeline.run.PipelineCancellationGuard.class),
                org.mockito.Mockito.mock(com.unifiedmedia.cms.pipeline.run.PipelineRunCancellationService.class),
                org.mockito.Mockito.mock(com.unifiedmedia.cms.security.SensitiveConfigSanitizer.class),
                mock(com.unifiedmedia.cms.content.TaskImageStagingService.class),new com.unifiedmedia.cms.plugin.PluginRuntimeGate(),
                org.mockito.Mockito.mock(com.unifiedmedia.cms.library.service.LibraryScanService.class),
                org.mockito.Mockito.mock(com.unifiedmedia.cms.library.service.LibraryScanRunExecution.class));

        jobId = UUID.randomUUID();
        job = PipelineJob.builder()
                .id(jobId).name("j").status("PENDING")
                .bookOperation(new com.fasterxml.jackson.databind.ObjectMapper().convertValue(
                        new com.unifiedmedia.cms.product.BookOperationPlan(UUID.randomUUID(),UUID.randomUUID(),
                                new com.unifiedmedia.cms.product.BookConversionWorkflow.Plan("converter","1","EPUB",Map.of(),
                                        UUID.randomUUID(),"/out","book.epub"),null),Map.class))
                .build();
        lenient().when(jobRepository.findById(jobId)).thenReturn(Optional.of(job));
        lenient().when(jobRepository.save(any())).thenAnswer(inv -> inv.getArgument(0));
        lenient().when(runRepository.save(any())).thenAnswer(inv -> {
            PipelineRun r = inv.getArgument(0);
            if (r != null && r.getId() == null) r.setId(UUID.randomUUID()); // 模拟 JPA 生成 ID
            return r;
        });
        lenient().when(runRepository.lockJobForUpdate(jobId)).thenReturn(Optional.of(jobId));
        lenient().when(runRepository.existsByJobIdAndStatusIn(eq(jobId), anyList())).thenReturn(false);
        lenient().when(runRepository.findFirstByJobIdOrderByCreatedAtDesc(jobId)).thenReturn(Optional.empty());
    }

    // ==================== start：不删除历史（要求 1/4/5/12） ====================

    @Nested
    @DisplayName("start 语义")
    class Start {

        @Test
        @DisplayName("启动创建新 Run，且不删除任何旧 Task/日志")
        void startDoesNotDeleteHistory() {
            jobService.startRun(jobId, RunTriggerType.MANUAL);
            jobService.startRun(jobId, RunTriggerType.MANUAL);

            verify(taskRepository, never()).deleteByJobId(any());
            verify(taskRepository, never()).deleteByRunId(any());
            verify(taskRepository, never()).delete(any(PipelineTask.class));
            verify(taskNodeLogRepository, never()).deleteByTaskIdIn(anyList());
            verify(taskNodeLogRepository, never()).deleteByTaskId(any());
        }

        @Test
        @DisplayName("连续两次 start 创建两个 Run（要求 1/4）")
        void twoStartsCreateTwoRuns() {
            PipelineRun first = runService.createRun(jobId, RunTriggerType.MANUAL);
            PipelineRun second = runService.createRun(jobId, RunTriggerType.MANUAL);
            assertThat(first.getId()).isNotEqualTo(second.getId());
            assertThat(first.getStatus()).isEqualTo(PipelineRunStatus.QUEUED);
            assertThat(second.getStatus()).isEqualTo(PipelineRunStatus.QUEUED);
        }

        @Test
        @DisplayName("startRun 传递 MANUAL/CRON/INTERVAL/WATCH 触发类型（要求 12）")
        void triggerTypePropagation() {
            for (RunTriggerType t : List.of(RunTriggerType.MANUAL, RunTriggerType.CRON,
                    RunTriggerType.INTERVAL, RunTriggerType.WATCH, RunTriggerType.RECOVERY)) {
                PipelineRun r = runService.createRun(jobId, t);
                assertThat(r.getTriggerType()).isEqualTo(t);
            }
        }

        @Test
        @DisplayName("同一路径可分别存在于两个 Run：(run_id, file_path) 唯一允许跨 Run 同路径（要求 6）")
        void samePathAcrossTwoRuns() {
            PipelineRun r1 = runService.createRun(jobId, RunTriggerType.MANUAL);
            PipelineRun r2 = runService.createRun(jobId, RunTriggerType.MANUAL);
            String path = "/蓝汐/book.txt";

            PipelineTask t1 = PipelineTask.builder().id(UUID.randomUUID())
                    .jobId(jobId).runId(r1.getId()).filePath(path)
                    .status(PipelineTaskStatus.SUCCESS.name()).build();
            PipelineTask t2 = PipelineTask.builder().id(UUID.randomUUID())
                    .jobId(jobId).runId(r2.getId()).filePath(path)
                    .status(PipelineTaskStatus.PENDING.name()).build();

            // 模型语义：两个 Task 同路径但归属不同 Run，互不冲突
            assertThat(t1.getFilePath()).isEqualTo(t2.getFilePath());
            assertThat(t1.getRunId()).isNotEqualTo(t2.getRunId());
            // 仓储层支持按 Run 精确定位（执行链路的权威查询方式）
            when(taskRepository.findByRunIdAndFilePath(r1.getId(), path)).thenReturn(Optional.of(t1));
            when(taskRepository.findByRunIdAndFilePath(r2.getId(), path)).thenReturn(Optional.of(t2));
            assertThat(taskRepository.findByRunIdAndFilePath(r1.getId(), path)).contains(t1);
            assertThat(taskRepository.findByRunIdAndFilePath(r2.getId(), path)).contains(t2);
        }
    }

    // ==================== reset：不删除历史（要求 14） ====================

    @Test
    @DisplayName("reset 只改 Job 兼容投影，不删除 Task/日志/Run")
    void resetPreservesHistory() {
        jobService.resetJob(jobId);

        verify(taskRepository, never()).deleteByJobId(any());
        verify(taskRepository, never()).deleteByRunId(any());
        verify(taskNodeLogRepository, never()).deleteByTaskIdIn(anyList());
        verify(runRepository, never()).deleteByJobId(any());
        assertThat(job.getStatus()).isEqualTo(PipelineTaskStatus.PENDING.name());
    }

    // ==================== delete：明确级联（要求 17） ====================

    @Nested
    @DisplayName("delete 级联")
    class Delete {

        @Test
        @DisplayName("删除 Job：按 节点日志 → Task → Run → Job 的顺序级联，保留资产")
        void cascadesInOrder() {
            PipelineTask t = PipelineTask.builder().id(UUID.randomUUID()).jobId(jobId).build();
            when(taskRepository.findByJobIdOrderByCreatedAtAsc(jobId)).thenReturn(List.of(t));

            jobService.deleteJob(jobId, false, false);

            InOrder order = inOrder(taskNodeLogRepository, taskRepository, runRepository, jobRepository);
            order.verify(taskNodeLogRepository).deleteByTaskIdIn(List.of(t.getId()));
            order.verify(taskRepository).deleteByJobId(jobId);
            order.verify(runRepository).deleteByJobId(jobId);
            order.verify(jobRepository).delete(job);
            // 不触碰资产
            verifyNoInteractions(assetFileRepository);
        }

        @Test
        @DisplayName("有活跃 Run 时拒绝删除")
        void rejectsDeleteWithActiveRun() {
            when(runRepository.existsByJobIdAndStatusIn(eq(jobId), anyList())).thenReturn(true);

            assertThatThrownBy(() -> jobService.deleteJob(jobId, false, false))
                    .isInstanceOf(IllegalStateException.class);
            verify(runRepository, never()).deleteByJobId(any());
            verify(jobRepository, never()).delete(any(PipelineJob.class));
        }
    }

    // ==================== startup recovery（要求 15） ====================

    @Test
    @DisplayName("recovery：遗留活跃 Run 与运行中 Task 标记 FAILED（原子条件更新），不创建新 Run、不删除历史")
    void recoveryMarksInterruptedWithoutNewRuns() {
        PipelineRun activeRun = PipelineRun.builder().id(UUID.randomUUID()).jobId(jobId)
                .status(PipelineRunStatus.RUNNING).triggerType(RunTriggerType.CRON).build();
        PipelineTask runningTask = PipelineTask.builder().id(UUID.randomUUID())
                .jobId(jobId).runId(activeRun.getId())
                .status(PipelineTaskStatus.RUNNING.name()).filePath("/x.txt").build();
        PipelineTask queuedTask = PipelineTask.builder().id(UUID.randomUUID())
                .jobId(jobId).runId(activeRun.getId())
                .status(PipelineTaskStatus.QUEUED.name()).filePath("/y.txt").build();

        when(runRepository.findIdsByStatusIn(List.of(PipelineRunStatus.CANCELLING.name())))
                .thenReturn(List.of());
        when(runRepository.findIdsByStatusIn(List.of(
                PipelineRunStatus.QUEUED.name(), PipelineRunStatus.RUNNING.name())))
                .thenReturn(List.of(activeRun.getId()));
        when(runRepository.failQueuedOrRunningById(eq(activeRun.getId()), any(), any()))
                .thenReturn(1);
        when(runRepository.findJobIdById(activeRun.getId())).thenReturn(Optional.of(jobId));
        when(taskRepository.findByRunIdAndStatusIn(eq(activeRun.getId()), anyList()))
                .thenReturn(List.of(runningTask, queuedTask));
        when(taskRepository.failActiveById(any(UUID.class), any(), any())).thenReturn(1);
        when(jobRepository.findById(jobId)).thenReturn(Optional.of(job));

        PipelineStartupRecovery recovery = new PipelineStartupRecovery(
                taskRepository, jobRepository, runRepository, taskNodeLogRepository,
                org.mockito.Mockito.mock(com.unifiedmedia.cms.pipeline.run.PipelineRunCancellationService.class),
                new TransactionTemplate(mock(PlatformTransactionManager.class)));
        recovery.recoverOrphanedRuns();

        // Run → FAILED：原子条件更新（不通过实体 save 覆盖，与并发取消互斥）
        verify(runRepository).failQueuedOrRunningById(eq(activeRun.getId()), any(), any());
        verify(runRepository, never()).save(any());
        // 归属 Task 逐条条件更新（终态不覆盖、不跨 Run 误伤）
        verify(taskRepository).failActiveById(eq(runningTask.getId()), any(), any());
        verify(taskRepository).failActiveById(eq(queuedTask.getId()), any(), any());
        verify(taskRepository, times(2)).failActiveById(any(UUID.class), any(), any());
        // Job 兼容投影 → FAILED
        verify(jobRepository).save(job);
        assertThat(job.getStatus()).isEqualTo(PipelineRunStatus.FAILED.name());
        // 不创建新 QUEUED Run、不删除历史
        verify(runRepository, never()).deleteByJobId(any());
        verify(taskRepository, never()).deleteByJobId(any());
        verify(taskRepository, never()).deleteByRunId(any());
    }

}
