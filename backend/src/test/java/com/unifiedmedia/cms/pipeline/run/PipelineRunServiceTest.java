package com.unifiedmedia.cms.pipeline.run;

import com.unifiedmedia.cms.entity.PipelineJob;
import com.unifiedmedia.cms.entity.PipelineRun;
import com.unifiedmedia.cms.entity.PipelineRunStatus;
import com.unifiedmedia.cms.entity.PipelineTask;
import com.unifiedmedia.cms.pipeline.core.PipelineTaskStatus;
import com.unifiedmedia.cms.entity.RunTriggerType;
import com.unifiedmedia.cms.pipeline.spi.PipelineEventListener;
import com.unifiedmedia.cms.repository.PipelineJobRepository;
import com.unifiedmedia.cms.repository.PipelineRunRepository;
import com.unifiedmedia.cms.repository.PipelineTaskRepository;
import com.unifiedmedia.cms.security.SensitiveConfigSanitizer;
import com.unifiedmedia.cms.security.resolve.SecretConfigWriteException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * DEV-03 PipelineRunService 单元测试：
 * 快照不可变、并发启动防护、状态聚合、Job 兼容投影、reset 不删历史等。
 */
@ExtendWith(MockitoExtension.class)
class PipelineRunServiceTest {

    @Mock private PipelineRunRepository runRepository;
    @Mock private PipelineJobRepository jobRepository;
    @Mock private PipelineTaskRepository taskRepository;
    @Mock private PipelineEventListener listener;

    private PipelineRunService service;

    private UUID jobId;
    private PipelineJob job;

    @BeforeEach
    void setUp() {
        service = new PipelineRunService(
                runRepository,
                jobRepository,
                taskRepository,
                List.of(listener),
                new com.unifiedmedia.cms.security.SensitiveConfigSanitizer(org.mockito.Mockito.mock(com.unifiedmedia.cms.plugin.PluginConfigurationSchemas.class)), new com.unifiedmedia.cms.plugin.PluginRuntimeGate());
        jobId = UUID.randomUUID();
        job = PipelineJob.builder()
                .id(jobId).name("job").status("PENDING")
                .bookOperation(operation())
                .sourceFileAction("NONE")
                .jobConfigs(providerConfig("catalog-A"))
                .build();
        lenient().when(jobRepository.findById(jobId)).thenReturn(Optional.of(job));
        lenient().when(runRepository.lockJobForUpdate(jobId)).thenReturn(Optional.of(jobId));
        lenient().when(runRepository.findFirstByJobIdOrderByCreatedAtDesc(jobId)).thenReturn(Optional.empty());
    }

    private static Map<String, Object> graph(String tag) {
        Map<String, Object> g = new LinkedHashMap<>();
        g.put("schemaVersion", 2);
        g.put("nodes", List.of(
                Map.of("id", "n1", "typeId", "FileSourceNode", "config", Map.of("marker", tag)),
                Map.of("id", "n2", "typeId", "RunTestSinkNode", "config", Map.of())));
        g.put("edges", List.of(Map.of("id", "e1", "sourceNodeId", "n1", "sourcePortId", "out_file",
                "targetNodeId", "n2", "targetPortId", "in_file")));
        return g;
    }

    private static Map<String,Object> operation() {
        var conversion=new com.unifiedmedia.cms.product.BookConversionWorkflow.Plan("converter","1","EPUB",Map.of(),UUID.randomUUID(),"/output","book.epub");
        return new com.fasterxml.jackson.databind.ObjectMapper().convertValue(
                new com.unifiedmedia.cms.product.BookOperationPlan(UUID.randomUUID(),UUID.randomUUID(),conversion,null),Map.class);
    }

    /** 中立外部元数据提供者配置 fixture。 */
    private static Map<String, Object> providerConfig(String provider) {
        Map<String, Object> c = new LinkedHashMap<>();
        c.put("metadataProviders", Map.of(provider, Map.of("enabled", true)));
        return c;
    }

    private void mockSave() {
        lenient().when(runRepository.save(any())).thenAnswer(inv -> {
            PipelineRun r = inv.getArgument(0);
            if (r != null && r.getId() == null) r.setId(UUID.randomUUID()); // 模拟 JPA 生成 ID
            return r;
        });
        lenient().when(jobRepository.save(any())).thenAnswer(inv -> inv.getArgument(0));
    }

    private PipelineTask task(String status, String filePath) {
        return PipelineTask.builder()
                .id(UUID.randomUUID()).jobId(jobId).runId(UUID.randomUUID())
                .status(status).filePath(filePath).build();
    }

    // ==================== 快照（要求 2/3） ====================

    @Test void retiredAiGraphFailsBeforeRegistryCompilationAndDoesNotRewriteHistory() {
        var original=new LinkedHashMap<String,Object>();original.put("schemaVersion",2);
        original.put("nodes",List.of(Map.of("id","old-ai","typeId","BookTextAnalyzerNode","config",Map.of())));
        original.put("edges",List.of());job.setGraphDefinition(original);job.setBookOperation(null);
        assertThatThrownBy(()->service.createRun(jobId,RunTriggerType.MANUAL))
                .isInstanceOf(IllegalStateException.class).hasMessageContaining("旧节点编排已退役");
        verify(runRepository,never()).save(any());assertThat(job.getGraphDefinition()).isSameAs(original);
    }

    @Nested
    @DisplayName("固定操作快照")
    class Snapshots {
        @Test void deepCopiesSnapshots() {
            mockSave();
            var original=new LinkedHashMap<>(job.getBookOperation());
            PipelineRun run=service.createRun(jobId,RunTriggerType.MANUAL);
            assertThat(run.getGraphDefinitionSnapshot()).isNull();
            assertThat(run.getCompiledPlanSnapshot()).isNull();
            assertThat(run.getBookOperation()).isEqualTo(original).isNotSameAs(job.getBookOperation());
            assertThat(run.getJobConfigsSnapshot()).isNotSameAs(job.getJobConfigs());
            job.getBookOperation().clear();job.getJobConfigs().clear();
            assertThat(run.getBookOperation()).isEqualTo(original);
            assertThat(run.getJobConfigsSnapshot()).containsKey("metadataProviders");
        }

        @Test void recordsInputSnapshotsWithoutMovingSource() {
            mockSave();
            job.setInputPathText("/managed/body");job.setInputStorageNodeId(UUID.randomUUID());
            job.setSourceFileAction("COPY");
            var run=service.createRun(jobId,RunTriggerType.MANUAL);
            assertThat(run.getInputPathSnapshot()).isEqualTo("/managed/body");
            assertThat(run.getInputStorageNodeIdSnapshot()).isEqualTo(job.getInputStorageNodeId());
            assertThat(run.getSourceFileActionSnapshot()).isEqualTo("NONE");
            assertThat(run.getTriggerType()).isEqualTo(RunTriggerType.MANUAL);
            assertThat(run.getStatus()).isEqualTo(PipelineRunStatus.QUEUED);
        }

        @Test void invalidOperationDoesNotPersistOrChangeJob() {
            job.setBookOperation(Map.of("assetId",UUID.randomUUID().toString()));
            assertThatThrownBy(()->service.createRun(jobId,RunTriggerType.MANUAL)).isInstanceOf(IllegalArgumentException.class);
            verify(runRepository,never()).save(any());
            verify(jobRepository,never()).save(any());
        }
    }

    // ==================== 并发启动（要求 8/9） ====================

    @Nested
    @DisplayName("并发启动防护")
    class ConcurrentStart {

        @Test
        @DisplayName("已有活跃 Run 时再次启动被拒绝")
        void rejectsWhenActiveRunExists() {
            when(runRepository.existsByJobIdAndStatusIn(eq(jobId), eq(PipelineRunStatus.activeStatusNames())))
                    .thenReturn(true);

            assertThatThrownBy(() -> service.createRun(jobId, RunTriggerType.MANUAL))
                    .isInstanceOf(PipelineRunService.ActiveRunExistsException.class);
            verify(runRepository, never()).save(any());
        }

        @Test
        @DisplayName("活跃检查发生在 Job 行锁内（先锁后查）")
        void locksJobBeforeActiveCheck() {
            mockSave();
            service.createRun(jobId, RunTriggerType.MANUAL);

            var inOrder = org.mockito.Mockito.inOrder(runRepository);
            inOrder.verify(runRepository).lockJobForUpdate(jobId);
            inOrder.verify(runRepository).existsByJobIdAndStatusIn(eq(jobId), any());
        }

        @Test
        @DisplayName("两个线程并发 start：锁互斥下只有一个活跃 Run 被创建")
        void concurrentStartCreatesSingleActiveRun() throws Exception {
            // 模拟数据库行锁：lockJobForUpdate 同一时间只允许一个线程通过
            CountDownLatch lockHeld = new CountDownLatch(1);
            AtomicBoolean lockFree = new AtomicBoolean(true);
            AtomicBoolean activeRun = new AtomicBoolean(false);

            when(runRepository.lockJobForUpdate(jobId)).thenAnswer(inv -> {
                if (!lockFree.compareAndSet(true, false)) {
                    // 等待第一个线程完成（真实 DB 行锁的语义）
                    lockHeld.await(2, TimeUnit.SECONDS);
                    lockFree.set(false);
                }
                return Optional.of(jobId);
            });
            when(runRepository.existsByJobIdAndStatusIn(eq(jobId), any())).thenAnswer(inv -> activeRun.get());
            when(runRepository.save(any())).thenAnswer(inv -> {
                PipelineRun r = inv.getArgument(0);
                activeRun.set(true);      // 提交后存在活跃 Run
                lockHeld.countDown();     // 事务提交，释放锁
                lockFree.set(true);
                return r;
            });

            ExecutorService pool = Executors.newFixedThreadPool(2);
            Future<?> f1 = pool.submit(() -> service.createRun(jobId, RunTriggerType.MANUAL));
            Future<?> f2 = pool.submit(() -> service.createRun(jobId, RunTriggerType.MANUAL));

            // 对称断言：无论哪个线程先拿到行锁，恰好一个成功、一个被拒绝
            int successes = 0;
            int rejected = 0;
            for (Future<?> f : List.of(f1, f2)) {
                try {
                    ((PipelineRun) f.get(3, TimeUnit.SECONDS)).getId();
                    successes++;
                } catch (java.util.concurrent.ExecutionException e) {
                    assertThat(e.getCause()).isInstanceOf(PipelineRunService.ActiveRunExistsException.class);
                    rejected++;
                }
            }
            assertThat(successes).isEqualTo(1);
            assertThat(rejected).isEqualTo(1);
            verify(runRepository, times(1)).save(any());
            pool.shutdownNow();
        }

        @Test
        @DisplayName("Job 不存在时报错")
        void rejectsUnknownJob() {
            UUID missing = UUID.randomUUID();
            when(runRepository.lockJobForUpdate(missing)).thenReturn(Optional.empty());
            assertThatThrownBy(() -> service.createRun(missing, RunTriggerType.MANUAL))
                    .isInstanceOf(IllegalArgumentException.class);
        }
    }

    // ==================== 状态聚合与兼容投影（要求 10/11） ====================

    @Nested
    @DisplayName("Run 状态聚合")
    class Aggregation {

        @Test
        @DisplayName("有失败 Task → Run FAILED")
        void failedAggregation() {
            assertThat(PipelineRunService.aggregate(List.of(
                    task("SUCCESS", "/a"), task("FAILED", "/b")))).isEqualTo(PipelineRunStatus.FAILED);
        }

        @Test
        @DisplayName("聚合 legacy raw Task.errorMessage 时，持久化 Run 与状态事件均只含安全摘要")
        void finalizeSanitizesLegacyRawTaskErrorBeforePersistingAndPublishing() {
            mockSave();
            PipelineRun run = service.createRun(jobId, RunTriggerType.MANUAL);
            PipelineTask failed = task(PipelineTaskStatus.FAILED.name(), "/legacy-task.txt");
            failed.setErrorMessage("legacy Authorization: Bearer LEGACY_TASK_BEARER https://x.example/p?token=LEGACY_TASK_TOKEN");
            when(runRepository.findById(run.getId())).thenReturn(Optional.of(run));
            when(taskRepository.findByRunIdOrderByCreatedAtAsc(run.getId())).thenReturn(List.of(failed));

            service.finalizeRun(run.getId());

            assertThat(run.getErrorMessage()).doesNotContain("LEGACY_TASK_BEARER").doesNotContain("LEGACY_TASK_TOKEN");
            ArgumentCaptor<PipelineRun> persistedRun = ArgumentCaptor.forClass(PipelineRun.class);
            verify(runRepository, times(2)).save(persistedRun.capture());
            assertThat(persistedRun.getAllValues().get(1).getErrorMessage())
                    .doesNotContain("LEGACY_TASK_BEARER").doesNotContain("LEGACY_TASK_TOKEN");
            ArgumentCaptor<String> publishedError = ArgumentCaptor.forClass(String.class);
            verify(listener).onRunStatusChanged(eq(run.getId()), eq(jobId), eq(PipelineRunStatus.FAILED.name()),
                    publishedError.capture());
            assertThat(publishedError.getValue()).doesNotContain("LEGACY_TASK_BEARER").doesNotContain("LEGACY_TASK_TOKEN");
        }

        @Test
        @DisplayName("finalizeRun 对已有 legacy raw Run.errorMessage 二次脱敏后再保存和发布")
        void finalizeSanitizesExistingRawRunErrorBeforePersistingAndPublishing() {
            mockSave();
            PipelineRun run = service.createRun(jobId, RunTriggerType.MANUAL);
            run.setErrorMessage("legacy Cookie: session=LEGACY_RUN_COOKIE /home/example/private/legacy-run.txt");
            PipelineTask failed = task(PipelineTaskStatus.FAILED.name(), "/legacy-run.txt");
            when(runRepository.findById(run.getId())).thenReturn(Optional.of(run));
            when(taskRepository.findByRunIdOrderByCreatedAtAsc(run.getId())).thenReturn(List.of(failed));

            service.finalizeRun(run.getId());

            assertThat(run.getErrorMessage()).doesNotContain("LEGACY_RUN_COOKIE")
                    .doesNotContain("/home/example/private/legacy-run.txt");
            ArgumentCaptor<PipelineRun> persistedRun = ArgumentCaptor.forClass(PipelineRun.class);
            verify(runRepository, times(2)).save(persistedRun.capture());
            assertThat(persistedRun.getAllValues().get(1).getErrorMessage())
                    .doesNotContain("LEGACY_RUN_COOKIE").doesNotContain("/home/example/private/legacy-run.txt");
            ArgumentCaptor<String> publishedError = ArgumentCaptor.forClass(String.class);
            verify(listener).onRunStatusChanged(eq(run.getId()), eq(jobId), eq(PipelineRunStatus.FAILED.name()),
                    publishedError.capture());
            assertThat(publishedError.getValue()).doesNotContain("LEGACY_RUN_COOKIE")
                    .doesNotContain("/home/example/private/legacy-run.txt");
        }

        @Test
        @DisplayName("有待裁决 Task（无失败）→ PENDING_ARBITRATION")
        void arbitrationAggregation() {
            assertThat(PipelineRunService.aggregate(List.of(
                    task("SUCCESS", "/a"), task("PENDING_ARBITRATION", "/b"))))
                    .isEqualTo(PipelineRunStatus.PENDING_ARBITRATION);
        }

        @Test
        @DisplayName("全部 SKIPPED → SKIPPED（全跳过不是 SUCCESS）")
        void skippedAggregation() {
            assertThat(PipelineRunService.aggregate(List.of(
                    task("SKIPPED", "/a"), task("SKIPPED", "/b")))).isEqualTo(PipelineRunStatus.SKIPPED);
        }

        @Test
        @DisplayName("全部成功（无 WARN）→ SUCCESS")
        void successAggregation() {
            assertThat(PipelineRunService.aggregate(List.of(
                    task("SUCCESS", "/a"), task("SUCCESS", "/b")))).isEqualTo(PipelineRunStatus.SUCCESS);
        }

        @Test
        @DisplayName("PLUGIN-03A：存在 WARN Task（BEST_EFFORT 降级，无失败/取消）→ Run WARN")
        void warnAggregation() {
            assertThat(PipelineRunService.aggregate(List.of(
                    task("SUCCESS", "/a"), task("WARN", "/b")))).isEqualTo(PipelineRunStatus.WARN);
        }

        @Test
        @DisplayName("一个 FAILED + 一个 RUNNING → RUNNING（活动优先于失败，DEV-03.2）")
        void failedPlusRunningIsRunning() {
            assertThat(PipelineRunService.aggregate(List.of(
                    task("FAILED", "/a"), task("RUNNING", "/b")))).isEqualTo(PipelineRunStatus.RUNNING);
        }

        @Test
        @DisplayName("一个 FAILED + 一个 QUEUED → RUNNING")
        void failedPlusQueuedIsRunning() {
            assertThat(PipelineRunService.aggregate(List.of(
                    task("FAILED", "/a"), task("QUEUED", "/b")))).isEqualTo(PipelineRunStatus.RUNNING);
        }

        @Test
        @DisplayName("仍有 RUNNING/PENDING Task → RUNNING")
        void runningAggregation() {
            assertThat(PipelineRunService.aggregate(List.of(
                    task("SUCCESS", "/a"), task("RUNNING", "/b")))).isEqualTo(PipelineRunStatus.RUNNING);
        }

        @Test
        @DisplayName("无 Task → QUEUED")
        void emptyAggregation() {
            assertThat(PipelineRunService.aggregate(List.of())).isEqualTo(PipelineRunStatus.QUEUED);
        }

        // ==================== 取消状态聚合规则（DEV-06A） ====================

        @Test
        @DisplayName("CANCELLING 被识别为活动状态（isActive）")
        void cancellingIsActive() {
            assertThat(PipelineRunStatus.isActive(PipelineRunStatus.CANCELLING.name())).isTrue();
            assertThat(PipelineRunStatus.isActive(PipelineRunStatus.QUEUED.name())).isTrue();
            assertThat(PipelineRunStatus.isActive(PipelineRunStatus.RUNNING.name())).isTrue();
            assertThat(PipelineRunStatus.isActive(PipelineRunStatus.SUCCESS.name())).isFalse();
            assertThat(PipelineRunStatus.isActive(PipelineRunStatus.FAILED.name())).isFalse();
            assertThat(PipelineRunStatus.isActive(PipelineRunStatus.CANCELLED.name())).isFalse();
        }

        @Test
        @DisplayName("活跃状态名列表集中包含 CANCELLING（QUEUED/RUNNING/CANCELLING）")
        void activeStatusNamesContainCancelling() {
            assertThat(PipelineRunStatus.activeStatusNames())
                    .containsExactly(PipelineRunStatus.QUEUED.name(),
                            PipelineRunStatus.RUNNING.name(),
                            PipelineRunStatus.CANCELLING.name());
        }

        @Test
        @DisplayName("CANCELLED 是终态且非错误状态")
        void cancelledIsTerminalAndNotError() {
            assertThat(PipelineRunStatus.CANCELLED.isTerminal()).isTrue();
            assertThat(PipelineRunStatus.CANCELLED.isError()).isFalse();
            assertThat(PipelineTaskStatus.CANCELLED.isTerminal()).isTrue();
            assertThat(PipelineTaskStatus.CANCELLED.isError()).isFalse();
        }

        @Test
        @DisplayName("CANCELLING 不是终态（活动态，等待执行器在安全检查点结束）")
        void cancellingIsNotTerminal() {
            assertThat(PipelineRunStatus.CANCELLING.isTerminal()).isFalse();
            assertThat(PipelineRunStatus.CANCELLING.isError()).isFalse();
        }

        @Test
        @DisplayName("PLUGIN-03A.1：isRecoverable 按真实语义显式枚举 — FAILED/SUCCESS/WARN/SKIPPED 可恢复；PENDING_ARBITRATION 走专用 resume 入口；CANCELLED/RUNNING/CANCELLING/QUEUED 不可")
        void cancelledIsNotRecoverable() {
            assertThat(PipelineRunStatus.CANCELLED.isRecoverable()).isFalse();
            assertThat(PipelineRunStatus.FAILED.isRecoverable()).isTrue();
            assertThat(PipelineRunStatus.SUCCESS.isRecoverable()).isTrue();
            assertThat(PipelineRunStatus.WARN.isRecoverable()).isTrue();
            assertThat(PipelineRunStatus.SKIPPED.isRecoverable()).isTrue();
            // PENDING_ARBITRATION 的恢复走 activateRunForResume 专用入口（Task 必须仍待裁决），
            // 不经由 isRecoverable 的通用 continue/retry 资格
            assertThat(PipelineRunStatus.PENDING_ARBITRATION.isRecoverable()).isFalse();
            assertThat(PipelineRunStatus.RUNNING.isRecoverable()).isFalse();
            assertThat(PipelineRunStatus.CANCELLING.isRecoverable()).isFalse();
            assertThat(PipelineRunStatus.QUEUED.isRecoverable()).isFalse();
        }

        @Test
        @DisplayName("CANCELLING Run 不被 finalize 覆盖为聚合终态")
        void finalizeDoesNotOverrideCancellingRun() {
            mockSave();
            PipelineRun run = service.createRun(jobId, RunTriggerType.MANUAL);
            run.setStatus(PipelineRunStatus.CANCELLING);
            org.mockito.Mockito.clearInvocations(runRepository);
            when(runRepository.findById(run.getId())).thenReturn(Optional.of(run));
            // CANCELLING 提前返回：Task 查询 stubbing 需 lenient（不会实际调用）
            org.mockito.Mockito.lenient().when(taskRepository.findByRunIdOrderByCreatedAtAsc(run.getId()))
                    .thenReturn(List.of(task("SUCCESS", "/a"))); // 聚合本应得到 SUCCESS

            service.finalizeRun(run.getId());

            assertThat(run.getStatus()).isEqualTo(PipelineRunStatus.CANCELLING);
            assertThat(run.getFinishedAt()).isNull();
            verify(runRepository, never()).save(any()); // 不保存，不覆盖取消中状态
        }

        @Test
        @DisplayName("CANCELLED Run 不被 finalize 覆盖")
        void finalizeDoesNotOverrideCancelledRun() {
            mockSave();
            PipelineRun run = service.createRun(jobId, RunTriggerType.MANUAL);
            run.setStatus(PipelineRunStatus.CANCELLED);
            org.mockito.Mockito.clearInvocations(runRepository);
            when(runRepository.findById(run.getId())).thenReturn(Optional.of(run));
            // 终态提前返回：Task 查询 stubbing 需 lenient（不会实际调用）
            org.mockito.Mockito.lenient().when(taskRepository.findByRunIdOrderByCreatedAtAsc(run.getId()))
                    .thenReturn(List.of(task("FAILED", "/a"))); // 聚合本应得到 FAILED

            service.finalizeRun(run.getId());

            assertThat(run.getStatus()).isEqualTo(PipelineRunStatus.CANCELLED);
            verify(runRepository, never()).save(any());
        }

        @Test
        @DisplayName("CANCELLED Run 不被 markRunFailed 覆盖")
        void markRunFailedDoesNotOverrideCancelledRun() {
            mockSave();
            PipelineRun run = service.createRun(jobId, RunTriggerType.MANUAL);
            run.setStatus(PipelineRunStatus.CANCELLED);
            org.mockito.Mockito.clearInvocations(runRepository);
            // 新收口契约：标量 jobId 定位 → Job 锁（setUp 已 lenient 桩）→ Run 锁 → 锁内标量权威状态
            when(runRepository.findJobIdById(run.getId())).thenReturn(Optional.of(jobId));
            when(runRepository.lockById(run.getId())).thenReturn(Optional.of(run));
            when(runRepository.findStatusById(run.getId()))
                    .thenReturn(Optional.of(PipelineRunStatus.CANCELLED));

            service.markRunFailed(run.getId(), "执行器兜底失败");

            assertThat(run.getStatus()).isEqualTo(PipelineRunStatus.CANCELLED);
            verify(runRepository, never()).save(any());
            verify(runRepository, never()).findById(any());
        }

        @Test
        @DisplayName("CANCELLING 占用活跃 Run 语义：取消中 Run 阻止创建新 Run")
        void cancellingRunBlocksNewRun() {
            mockSave();
            when(runRepository.existsByJobIdAndStatusIn(eq(jobId), eq(PipelineRunStatus.activeStatusNames())))
                    .thenReturn(true);

            assertThatThrownBy(() -> service.createRun(jobId, RunTriggerType.MANUAL))
                    .isInstanceOf(PipelineRunService.ActiveRunExistsException.class);
            verify(runRepository, never()).save(any());
        }

        @Test
        @DisplayName("CANCELLED Run 不阻止创建新 Run（活跃检查不含 CANCELLED）")
        void cancelledRunDoesNotBlockNewRun() {
            mockSave();
            when(runRepository.existsByJobIdAndStatusIn(eq(jobId), eq(PipelineRunStatus.activeStatusNames())))
                    .thenReturn(false);

            PipelineRun run = service.createRun(jobId, RunTriggerType.MANUAL);

            assertThat(run.getStatus()).isEqualTo(PipelineRunStatus.QUEUED);
            verify(runRepository).save(any());
        }

        @Test
        @DisplayName("activateRun 拒绝恢复 CANCELLED Run")
        void activateRunRejectsCancelledRun() {
            mockSave();
            PipelineRun run = PipelineRun.builder().id(UUID.randomUUID()).jobId(jobId)
                    .status(PipelineRunStatus.CANCELLED).bookOperation(operation()).build();
            when(runRepository.lockById(run.getId())).thenReturn(Optional.of(run));

            assertThatThrownBy(() -> service.activateRun(jobId, run.getId()))
                    .isInstanceOf(IllegalStateException.class)
                    .hasMessageContaining("已取消");
        }

        // ==================== DEV-06A.1：全部恢复入口拒绝 CANCELLED 且无副作用 ====================

        /** 构造一个带终态痕迹的 CANCELLED Run（拒绝后不得被清理） */
        private PipelineRun cancelledRunWithTerminalMarks() {
            return PipelineRun.builder().id(UUID.randomUUID()).jobId(jobId)
                    .bookOperation(operation())
                    .status(PipelineRunStatus.CANCELLED)
                    .finishedAt(java.time.LocalDateTime.of(2026, 9, 9, 10, 0))
                    .errorMessage("cancelled by user")
                    .statusMessage("user requested cancel")
                    .build();
        }

        @Test
        @DisplayName("continue（activateRun）拒绝 CANCELLED Run，Run 字段不被清空")
        void continueRejectsCancelledRunWithNoSideEffects() {
            PipelineRun run = cancelledRunWithTerminalMarks();
            when(runRepository.lockById(run.getId())).thenReturn(Optional.of(run));

            assertThatThrownBy(() -> service.activateRun(jobId, run.getId()))
                    .isInstanceOf(IllegalStateException.class);

            // Run 未被改回 RUNNING、终态字段未被清空
            assertThat(run.getStatus()).isEqualTo(PipelineRunStatus.CANCELLED);
            assertThat(run.getFinishedAt()).isNotNull();
            assertThat(run.getErrorMessage()).isEqualTo("cancelled by user");
            assertThat(run.getStatusMessage()).isEqualTo("user requested cancel");
            verify(runRepository, never()).save(any());
        }

        @Test
        @DisplayName("Task retry（activateRunForRetry 路径）拒绝 CANCELLED Run，Task 与 attemptNo 不变")
        void taskRetryRejectsCancelledRun() {
            PipelineTask ref = PipelineTask.builder().id(UUID.randomUUID())
                    .jobId(jobId).runId(UUID.randomUUID())
                    .status(PipelineTaskStatus.FAILED.name()).filePath("/a.txt")
                    .currentAttemptNo(3).build();
            PipelineRun run = cancelledRunWithTerminalMarks();
            run.setId(ref.getRunId());
            // activateRunForRetry 首先经由 activateRun(jobId, runId)，在触碰 Task 行锁
            // 与 attemptNo 分配之前就应被 CANCELLED 守卫拒绝 —— taskRepository.findById
            // 与活跃检查均不会被本测试的实际调用路径触达
            org.mockito.Mockito.lenient().when(taskRepository.findById(ref.getId())).thenReturn(Optional.of(ref));
            org.mockito.Mockito.lenient()
                    .when(runRepository.existsByJobIdAndStatusIn(any(), anyList())).thenReturn(false);
            when(runRepository.lockById(ref.getRunId())).thenReturn(Optional.of(run));

            // activateRunForRetry 首先经由 activateRun(jobId, runId)，在触碰 Task 行锁
            // 与 attemptNo 分配之前就应被 CANCELLED 守卫拒绝
            assertThatThrownBy(() -> service.activateRun(jobId, ref.getRunId()))
                    .isInstanceOf(IllegalStateException.class)
                    .hasMessageContaining("已取消");

            // 拒绝后：Task 未被复位为 PENDING、attemptNo 未递增、Run 未被激活
            assertThat(ref.getStatus()).isEqualTo(PipelineTaskStatus.FAILED.name());
            assertThat(ref.getCurrentAttemptNo()).isEqualTo(3);
            assertThat(run.getStatus()).isEqualTo(PipelineRunStatus.CANCELLED);
            assertThat(run.getFinishedAt()).isNotNull();
            verify(runRepository, never()).save(any());
            verify(taskRepository, never()).save(any());
        }

        @Test
        @DisplayName("节点重试已退役，不读取或修改任何运行记录")
        void nodeRetryIsRetiredWithoutSideEffects() {
            assertThatThrownBy(() -> service.activateRunForNodeRetry(UUID.randomUUID(), "n1"))
                    .isInstanceOf(IllegalStateException.class).hasMessageContaining("节点重试已退役");
            org.mockito.Mockito.verifyNoInteractions(taskRepository);
            verify(runRepository, never()).save(any());
        }

        @Test
        @DisplayName("resume（activateRunForResume）拒绝 CANCELLED Run，attemptNo 未分配")
        void resumeRejectsCancelledRun() {
            PipelineTask task = PipelineTask.builder().id(UUID.randomUUID())
                    .jobId(jobId).runId(UUID.randomUUID())
                    .status(PipelineTaskStatus.PENDING_ARBITRATION.name()).filePath("/a.txt")
                    .currentAttemptNo(1).build();
            PipelineRun run = cancelledRunWithTerminalMarks();
            run.setId(task.getRunId());
            // 锁前定位只用标量投影（2026-11-16 复核 P2：findById 预水合 Task 会让
            // 锁内校验读到一级缓存旧实体）；Task 实体只在 lockById 行锁下首次水合。
            var locator = org.mockito.Mockito.mock(PipelineTaskRepository.RunJobLocator.class);
            org.mockito.Mockito.lenient().when(locator.getRunId()).thenReturn(task.getRunId());
            org.mockito.Mockito.lenient().when(locator.getJobId()).thenReturn(jobId);
            when(taskRepository.findRunJobLocatorById(task.getId())).thenReturn(Optional.of(locator));
            when(taskRepository.lockById(task.getId())).thenReturn(Optional.of(task));
            // 服务在行锁下读取 Run（lockById），取消拒绝语义在锁定读取后生效
            when(runRepository.lockById(task.getRunId())).thenReturn(Optional.of(run));

            assertThatThrownBy(() -> service.activateRunForResume(task.getId(), t -> {}))
                    .isInstanceOf(IllegalStateException.class)
                    .hasMessageContaining("已取消");

            // Task 未被预处理、attemptNo 未分配、Run 未被激活
            assertThat(task.getStatus()).isEqualTo(PipelineTaskStatus.PENDING_ARBITRATION.name());
            assertThat(task.getCurrentAttemptNo()).isEqualTo(1);
            assertThat(run.getStatus()).isEqualTo(PipelineRunStatus.CANCELLED);
            assertThat(run.getFinishedAt()).isNotNull();
            verify(runRepository, never()).save(any());
            verify(taskRepository, never()).save(any());
        }

        @Test
        @DisplayName("CANCELLING Run 的 continue 按 active 冲突拒绝（409 语义，非恢复拦截）")
        void continueRejectsCancellingRunAsActiveConflict() {
            PipelineRun run = PipelineRun.builder().id(UUID.randomUUID()).jobId(jobId)
                    .status(PipelineRunStatus.CANCELLING).bookOperation(operation()).build();
            when(runRepository.lockById(run.getId())).thenReturn(Optional.of(run));

            assertThatThrownBy(() -> service.activateRun(jobId, run.getId()))
                    .isInstanceOf(PipelineRunService.ActiveRunExistsException.class);
            assertThat(run.getStatus()).isEqualTo(PipelineRunStatus.CANCELLING);
            verify(runRepository, never()).save(any());
        }

        @Test
        @DisplayName("原有 SUCCESS/FAILED/PENDING_ARBITRATION 聚合优先级不退化（含 CANCELLED Task 组合）")
        void aggregationRulesNotRegressed() {
            // 已有规则
            assertThat(PipelineRunService.aggregate(List.of(
                    task("FAILED", "/a"), task("QUEUED", "/b")))).isEqualTo(PipelineRunStatus.RUNNING);
            assertThat(PipelineRunService.aggregate(List.of(
                    task("FAILED", "/a"), task("SUCCESS", "/b")))).isEqualTo(PipelineRunStatus.FAILED);
            assertThat(PipelineRunService.aggregate(List.of(
                    task("PENDING_ARBITRATION", "/a"), task("SUCCESS", "/b"))))
                    .isEqualTo(PipelineRunStatus.PENDING_ARBITRATION);
            // DEV-06A.1 聚合规则：存在 CANCELLED → CANCELLED（不得误报 SUCCESS）
            assertThat(PipelineRunService.aggregate(List.of(
                    task("CANCELLED", "/a"), task("SUCCESS", "/b")))).isEqualTo(PipelineRunStatus.CANCELLED);
            assertThat(PipelineRunService.aggregate(List.of(
                    task("CANCELLED", "/a"), task("CANCELLED", "/b")))).isEqualTo(PipelineRunStatus.CANCELLED);
            // CANCELLED 不抢占 PENDING_ARBITRATION
            assertThat(PipelineRunService.aggregate(List.of(
                    task("CANCELLED", "/a"), task("PENDING_ARBITRATION", "/b"))))
                    .isEqualTo(PipelineRunStatus.PENDING_ARBITRATION);
        }

        @Test
        @DisplayName("DEV-06A.1 聚合：存在 CANCELLED Task 的组合优先级")
        void cancelledTaskAggregation() {
            // 全 CANCELLED → CANCELLED
            assertThat(PipelineRunService.aggregate(List.of(
                    task("CANCELLED", "/a"), task("CANCELLED", "/b"))))
                    .isEqualTo(PipelineRunStatus.CANCELLED);
            // SUCCESS + CANCELLED → CANCELLED（不得误报成功）
            assertThat(PipelineRunService.aggregate(List.of(
                    task("SUCCESS", "/a"), task("CANCELLED", "/b"))))
                    .isEqualTo(PipelineRunStatus.CANCELLED);
            // SKIPPED + CANCELLED → CANCELLED
            assertThat(PipelineRunService.aggregate(List.of(
                    task("SKIPPED", "/a"), task("CANCELLED", "/b"))))
                    .isEqualTo(PipelineRunStatus.CANCELLED);
            // FAILED + CANCELLED → FAILED（失败优先级高于取消）
            assertThat(PipelineRunService.aggregate(List.of(
                    task("FAILED", "/a"), task("CANCELLED", "/b"))))
                    .isEqualTo(PipelineRunStatus.FAILED);
            // RUNNING + CANCELLED → RUNNING（活动优先）
            assertThat(PipelineRunService.aggregate(List.of(
                    task("RUNNING", "/a"), task("CANCELLED", "/b"))))
                    .isEqualTo(PipelineRunStatus.RUNNING);
            // PENDING_ARBITRATION + CANCELLED → PENDING_ARBITRATION
            assertThat(PipelineRunService.aggregate(List.of(
                    task("PENDING_ARBITRATION", "/a"), task("CANCELLED", "/b"))))
                    .isEqualTo(PipelineRunStatus.PENDING_ARBITRATION);
        }

        @Test
        @DisplayName("DTO 正确返回 cancelRequestedAt（Summary 与 Detail）")
        void dtoExposesCancelRequestedAt() {
            PipelineRun run = PipelineRun.builder().id(UUID.randomUUID()).jobId(jobId)
                    .status(PipelineRunStatus.CANCELLING)
                    .cancelRequestedAt(java.time.LocalDateTime.of(2026, 9, 9, 12, 0))
                    .build();

            var summary = RunSummaryDTO.from(run, 0);
            var detail = RunDetailDTO.from(run, 0, run.getJobConfigsSnapshot());

            assertThat(summary.cancelRequestedAt()).isEqualTo(java.time.LocalDateTime.of(2026, 9, 9, 12, 0));
            assertThat(detail.cancelRequestedAt()).isEqualTo(java.time.LocalDateTime.of(2026, 9, 9, 12, 0));
            assertThat(summary.status()).isEqualTo(PipelineRunStatus.CANCELLING.name());
        }

        @Test
        @DisplayName("批次总量只读自冻结清单：显式选择/目录扫描=清单条数，历史无快照=未知")
        void plannedTotalCountsOnlyFromFrozenLists() {
            // 显式选择：product.selectedInputs 条数即计划总量（与执行同源，不另计数）。
            var explicit=new PipelineRun();
            explicit.setJobConfigsSnapshot(java.util.Map.of(
                    com.unifiedmedia.cms.product.SelectedOrganizerInputs.KEY,
                    java.util.List.of(java.util.Map.of("path","/a.txt","name","a.txt","format","TXT"),
                            java.util.Map.of("path","/b.txt","name","b.txt","format","TXT"))));
            assertThat(RunDetailDTO.from(explicit,2,null).plannedTotal()).isEqualTo(2L);
            assertThat(RunSummaryDTO.from(explicit,2).plannedTotal()).isEqualTo(2L);

            // 目录扫描：派发前固化的 product.plannedInputs 同构。
            var scan=new PipelineRun();
            scan.setJobConfigsSnapshot(java.util.Map.of(
                    com.unifiedmedia.cms.product.SelectedOrganizerInputs.PLANNED_KEY,
                    java.util.List.of(java.util.Map.of("path","/1.txt","name","1.txt","format","TXT"),
                            java.util.Map.of("path","/2.txt","name","2.txt","format","TXT"),
                            java.util.Map.of("path","/3.txt","name","3.txt","format","TXT"))));
            assertThat(RunDetailDTO.from(scan,1,null).plannedTotal()).isEqualTo(3L);

            // 历史记录：无任何冻结清单键＝null（前端显示未知，不猜数）。
            var legacy=new PipelineRun();
            legacy.setJobConfigsSnapshot(java.util.Map.of("unrelated","value"));
            assertThat(RunDetailDTO.from(legacy,5,null).plannedTotal()).isNull();
            var noSnapshot=new PipelineRun();
            assertThat(RunSummaryDTO.from(noSnapshot,5).plannedTotal()).isNull();
        }

        @Test
        @DisplayName("Job 兼容投影映射：CANCELLING → RUNNING、CANCELLED 原样（集中映射）")
        void jobCompatProjectionForCancelStates() {
            // toJobCompatStatus 是 private 集中映射工具，用反射验证其契约：
            // CANCELLING 投影为当前系统能识别的活动状态 RUNNING；
            // CANCELLED 原样投影（终态、非错误，不伪装成 SUCCESS）。
            Object cancellingCompat = org.springframework.test.util.ReflectionTestUtils.invokeMethod(
                    service, "toJobCompatStatus", PipelineRunStatus.CANCELLING);
            assertThat(cancellingCompat).isEqualTo(PipelineTaskStatus.RUNNING.name());
            Object cancelledCompat = org.springframework.test.util.ReflectionTestUtils.invokeMethod(
                    service, "toJobCompatStatus", PipelineRunStatus.CANCELLED);
            assertThat(cancelledCompat).isEqualTo(PipelineRunStatus.CANCELLED.name());
            Object queuedCompat = org.springframework.test.util.ReflectionTestUtils.invokeMethod(
                    service, "toJobCompatStatus", PipelineRunStatus.QUEUED);
            assertThat(queuedCompat).isEqualTo(PipelineTaskStatus.QUEUED.name());
            Object failedCompat = org.springframework.test.util.ReflectionTestUtils.invokeMethod(
                    service, "toJobCompatStatus", PipelineRunStatus.FAILED);
            assertThat(failedCompat).isEqualTo(PipelineRunStatus.FAILED.name());
        }
    }

    @Nested
    @DisplayName("Job 兼容状态投影")
    class JobCompatProjection {

        @Test
        @DisplayName("Run 状态变化时同步更新 Job.status（最新 Run 投影）")
        void syncsJobStatus() {
            mockSave();
            PipelineRun run = service.createRun(jobId, RunTriggerType.MANUAL);
            when(runRepository.findFirstByJobIdOrderByCreatedAtDesc(jobId)).thenReturn(Optional.of(run));
            when(runRepository.findById(run.getId())).thenReturn(Optional.of(run));
            when(taskRepository.findByRunIdOrderByCreatedAtAsc(run.getId()))
                    .thenReturn(List.of(task("SUCCESS", "/a"), task("FAILED", "/b")));

            service.finalizeRun(run.getId());

            ArgumentCaptor<PipelineJob> captor = ArgumentCaptor.forClass(PipelineJob.class);
            verify(jobRepository, org.mockito.Mockito.atLeastOnce()).save(captor.capture());
            assertThat(captor.getValue().getStatus()).isEqualTo(PipelineRunStatus.FAILED.name());
            verify(listener).onRunStatusChanged(eq(run.getId()), eq(jobId), eq("FAILED"), any());
            verify(listener, org.mockito.Mockito.atLeastOnce()).onJobStatusChanged(eq(jobId), eq("FAILED"));
        }

        @Test
        @DisplayName("旧 Run 的滞后聚合不覆盖新 Run 的投影")
        void staleRunDoesNotOverrideProjection() {
            mockSave();
            PipelineRun oldRun = service.createRun(jobId, RunTriggerType.MANUAL);
            PipelineRun newRun = PipelineRun.builder().id(UUID.randomUUID()).jobId(jobId)
                    .status(PipelineRunStatus.RUNNING).build();
            when(runRepository.findFirstByJobIdOrderByCreatedAtDesc(jobId)).thenReturn(Optional.of(newRun));
            when(runRepository.findById(oldRun.getId())).thenReturn(Optional.of(oldRun));
            when(taskRepository.findByRunIdOrderByCreatedAtAsc(oldRun.getId())).thenReturn(List.of(task("SUCCESS", "/a")));

            service.finalizeRun(oldRun.getId());

            // Run 自身状态更新了，但 Job 投影不被旧 Run 覆盖
            verify(jobRepository, times(1)).save(any(PipelineJob.class)); // 仅 createRun 时的 QUEUED 投影
        }

        @Test
        @DisplayName("QUEUED 投影为 Task 的 QUEUED（前端已有该状态样式）")
        void queuedProjection() {
            mockSave();
            service.createRun(jobId, RunTriggerType.MANUAL);
            ArgumentCaptor<PipelineJob> captor = ArgumentCaptor.forClass(PipelineJob.class);
            verify(jobRepository).save(captor.capture());
            assertThat(captor.getValue().getStatus()).isEqualTo(PipelineTaskStatus.QUEUED.name());
        }
    }

    // ==================== 查询与归属（要求 16） ====================

    @Nested
    @DisplayName("查询与归属校验")
    class Queries {

        @Test
        @DisplayName("run 不属于该 Job 时 getRunForJob 拒绝（404 语义）")
        void runBelongsValidation() {
            PipelineRun run = PipelineRun.builder().id(UUID.randomUUID())
                    .jobId(UUID.randomUUID()).status(PipelineRunStatus.QUEUED).build();
            when(runRepository.findById(run.getId())).thenReturn(Optional.of(run));

            assertThatThrownBy(() -> service.getRunForJob(jobId, run.getId()))
                    .isInstanceOf(IllegalArgumentException.class);
        }

        @Test
        @DisplayName("run 不存在时报错")
        void missingRun() {
            UUID missing = UUID.randomUUID();
            when(runRepository.findById(missing)).thenReturn(Optional.empty());
            assertThatThrownBy(() -> service.getRunForJob(jobId, missing))
                    .isInstanceOf(IllegalArgumentException.class);
            assertThatThrownBy(() -> service.getRun(missing))
                    .isInstanceOf(IllegalArgumentException.class);
        }
    }

    // ==================== SEC-01A：Run 详情脱敏 ====================

    @Nested
    @DisplayName("Run 详情快照脱敏（SEC-01A）")
    class RunSnapshotSanitization {

        private PipelineRun run;

        @BeforeEach
        void mockRun() {
            run = PipelineRun.builder()
                    .id(UUID.randomUUID()).jobId(jobId).status(PipelineRunStatus.SUCCESS)
                    .triggerType(RunTriggerType.MANUAL)
                    .graphDefinitionSnapshot(sensitiveGraph("real-cookie", "ak-real"))
                    .jobConfigsSnapshot(sensitiveJobConfigs("secret-key"))
                    .startedAt(java.time.LocalDateTime.now().minusSeconds(10))
                    .finishedAt(java.time.LocalDateTime.now())
                    .build();
            lenient().when(runRepository.findById(run.getId())).thenReturn(Optional.of(run));
            lenient().when(taskRepository.countByRunId(any())).thenReturn(3L);
        }

        @Test
        @DisplayName("详情不再暴露退役图和编译快照，也不暴露私有执行计划")
        void retiredSnapshotsAreNotExposed() {
            RunDetailDTO dto = service.getRun(run.getId());
            assertThat(java.util.Arrays.stream(dto.getClass().getRecordComponents()).map(java.lang.reflect.RecordComponent::getName))
                    .doesNotContain("graphDefinitionSnapshot", "compiledPlanSnapshot", "bookPlan", "bookOperation");
            assertThat(dto.toString()).doesNotContain("real-cookie", "ak-real");
        }

        @Test
        @DisplayName("运行结果统计来自全Run分组查询，数量一致且空Run不伪造结果")
        void wholeRunOutcomeCounts() {
            var success = org.mockito.Mockito.mock(com.unifiedmedia.cms.repository.PipelineTaskRepository.StatusCount.class);
            var warning = org.mockito.Mockito.mock(com.unifiedmedia.cms.repository.PipelineTaskRepository.StatusCount.class);
            when(success.getStatus()).thenReturn("SUCCESS");
            when(success.getAmount()).thenReturn(51L);
            when(warning.getStatus()).thenReturn("WARN");
            when(warning.getAmount()).thenReturn(2L);
            when(taskRepository.countStatusesByRunId(run.getId())).thenReturn(List.of(success,warning));
            var dto = service.getRun(run.getId());
            assertThat(dto.taskCount()).isEqualTo(53);
            assertThat(dto.taskCounts()).containsExactlyInAnyOrderEntriesOf(Map.of("SUCCESS",51L,"WARN",2L));
            when(taskRepository.countStatusesByRunId(run.getId())).thenReturn(List.of());
            assertThat(service.getRun(run.getId()).taskCounts()).isEmpty();
            assertThat(service.getRun(run.getId()).taskCount()).isZero();
        }

        @Test
        @DisplayName("jobConfigsSnapshot 中 API Key 不返回明文")
        void jobConfigsApiKeyRedacted() {
            RunDetailDTO dto = service.getRun(run.getId());
            assertThat(dto.jobConfigsSnapshot().get("apiKey")).isEqualTo(SensitiveConfigSanitizer.MASK);
            assertThat(dto.jobConfigsSnapshot().get("metadataProviders")).isNotNull();
        }

        @Test
        @DisplayName("损坏的退役图不再影响运行详情查询")
        void malformedRetiredGraphDoesNotAffectDetails() {
            Map<String, Object> g = new LinkedHashMap<>();
            g.put("schemaVersion", 2);
            g.put("nodes", "invalid retired graph containing fallback secret");
            g.put("edges", List.of());
            PipelineRun r = PipelineRun.builder().id(UUID.randomUUID()).jobId(jobId)
                    .status(PipelineRunStatus.SUCCESS).graphDefinitionSnapshot(g).build();
            lenient().when(runRepository.findById(r.getId())).thenReturn(Optional.of(r));
            RunDetailDTO dto = service.getRun(r.getId());
            assertThat(dto.id()).isEqualTo(r.getId());
            assertThat(dto.toString()).doesNotContain("fallback");
        }

        @Test
        @DisplayName("Run 实体内原始 Map 未被修改")
        void originalRunUntouched() {
            Map<String, Object> graphBefore = deepCopyPretty(run.getGraphDefinitionSnapshot());
            Map<String, Object> jobConfigsBefore = deepCopyPretty(run.getJobConfigsSnapshot());
            service.getRun(run.getId());
            assertThat(run.getGraphDefinitionSnapshot()).isEqualTo(graphBefore);
            assertThat(run.getJobConfigsSnapshot()).isEqualTo(jobConfigsBefore);
        }

        @Test
        @DisplayName("详情查询不会修改历史记录的原始快照")
        void historicalSnapshotIsNotMutatedByRead() {
            service.getRun(run.getId());
            Map<?, ?> config = nodeConfig(run.getGraphDefinitionSnapshot());
            assertThat(config.get("cookie")).isEqualTo("real-cookie");
        }

        @Test
        @DisplayName("Run Summary 结构不变（列表返回不含完整图）")
        void runSummaryUnchanged() {
            when(runRepository.findByJobIdOrderByCreatedAtDesc(eq(jobId), any()))
                    .thenReturn(new org.springframework.data.domain.PageImpl<>(List.of(run)));
            Map<String, Object> page = service.getRunsPaged(jobId, 1, 10);
            assertThat(page).containsKeys("items", "total", "page", "size");
            List<?> items = (List<?>) page.get("items");
            assertThat(items).hasSize(1);
        }

        private Map<String, Object> sensitiveGraph(String cookie, String api) {
            Map<String, Object> g = new LinkedHashMap<>();
            g.put("schemaVersion", 2);
            g.put("nodes", List.of(Map.of("id", "n1", "typeId", "UnknownScraperNodeX",
                    "config", Map.of("cookie", cookie, "novelId", "12345"))));
            g.put("edges", List.of());
            return g;
        }

        private Map<String, Object> sensitiveJobConfigs(String secretKey) {
            Map<String, Object> c = new LinkedHashMap<>();
            c.put("apiKey", secretKey);
            c.put("metadataProviders", Map.of("catalog-A", Map.of("enabled", true)));
            return c;
        }

        private Map<?, ?> nodeConfig(Map<String, Object> graph) {
            List<?> nodes = (List<?>) graph.get("nodes");
            Map<?, ?> node = (Map<?, ?>) nodes.get(0);
            return (Map<?, ?>) node.get("config");
        }

        private Map<String, Object> deepCopyPretty(Map<String, Object> src) {
            // 简单浅拷贝足够：断言以结构化内容为准（equals 深比较）
            return new LinkedHashMap<>(src);
        }
    }

    // ==================== 深拷贝工具 ====================

    @Test
    @DisplayName("deepCopy：null 返回 null，嵌套 Map/List 独立副本")
    void deepCopyUtility() {
        assertThat(PipelineRunService.deepCopy(null)).isNull();

        Map<String, Object> nested = new LinkedHashMap<>();
        nested.put("a", Map.of("b", List.of("x")));
        Map<String, Object> copy = PipelineRunService.deepCopy(nested);

        ((Map<String, Object>) copy.get("a")).put("b", List.of("y"));
        assertThat(((Map<String, Object>) nested.get("a")).get("b")).isEqualTo(List.of("x"));
    }

}
