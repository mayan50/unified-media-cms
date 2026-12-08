package com.unifiedmedia.cms.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.unifiedmedia.cms.entity.PipelineRun;
import com.unifiedmedia.cms.entity.PipelineRunStatus;
import com.unifiedmedia.cms.entity.PipelineTask;
import com.unifiedmedia.cms.pipeline.core.AssetAssemblyOutcome;
import com.unifiedmedia.cms.pipeline.core.MetadataCompletenessChecker;
import com.unifiedmedia.cms.pipeline.core.PipelineTaskStatus;
import com.unifiedmedia.cms.pipeline.core.ScrapeStatus;
import com.unifiedmedia.cms.pipeline.core.SourceArbitrationRequest;
import com.unifiedmedia.cms.pipeline.core.VfsFile;
import com.unifiedmedia.cms.pipeline.run.PipelineRunService;
import com.unifiedmedia.cms.product.BookTaskEvents;
import com.unifiedmedia.cms.product.BookTaskExecutionStore;
import com.unifiedmedia.cms.repository.PipelineMetadataDecisionRepository;
import com.unifiedmedia.cms.repository.PipelineRunRepository;
import com.unifiedmedia.cms.repository.PipelineSourceArbitrationRepository;
import com.unifiedmedia.cms.repository.PipelineTaskRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.Mock;
import org.mockito.MockitoAnnotations;
import org.springframework.beans.factory.ObjectProvider;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;
import java.util.function.IntConsumer;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.when;

/**
 * 续跑凭据的生命周期回归 —— 走<b>真实的状态写入方法</b>，不是手工伪造决策 Map。
 *
 * <p>复核复现的真实反例：用户跳过来源后任务 {@code scrapeStatus=ARBITRATION_RESOLVED}；
 * 执行继续到"封面待选"或"必填资料待确认"时，只把 {@code status} 改回
 * {@code PENDING_ARBITRATION} 并写 {@code waiting.kind}，不清这个"已确认"值。
 * 旧判据只看状态组合，于是用户尚未确认的新等待阶段被当成"已裁决待续跑"，
 * 任务被自动反复执行（复核探针：drained=3、attemptNo=4）。
 *
 * <p>本测试用真实的 {@link BookTaskExecutionStore}（begin / awaitMissing / awaitCover /
 * awaitSource）推进任务状态，用真实的 {@link RunResumeHandover} 收割，因此
 * "未确认就停住"是状态链本身的性质，而不是测试桩的假设。
 */
class ResumeCredentialLifecycleTest {

    @Mock private PipelineRunRepository runs;
    @Mock private PipelineTaskRepository tasks;
    @Mock private PipelineSourceArbitrationRepository sources;
    @Mock private PipelineMetadataDecisionRepository metadataDecisions;
    @Mock private AssetDecisionService imageDecisions;
    @Mock private PipelineRunService runService;
    @Mock private PipelineJobService jobService;
    @Mock private ObjectProvider<PipelineJobService> jobProvider;
    @Mock private BookTaskEvents events;

    private final UUID runId = UUID.randomUUID();
    private final UUID worker = UUID.randomUUID();
    private final UUID node = UUID.randomUUID();

    private PipelineRun run;
    private PipelineTask task;
    private BookTaskExecutionStore store;
    private BookTaskExecutionStore.Lease lease;
    private RunResumeHandover handover;
    private VfsFile input;
    private final AtomicInteger executed = new AtomicInteger();

    @BeforeEach
    void setUp() throws Exception {
        MockitoAnnotations.openMocks(this);

        run = PipelineRun.builder()
                .id(runId).status(PipelineRunStatus.RUNNING)
                .executionOwner(worker).inputStorageNodeIdSnapshot(node).build();
        task = PipelineTask.builder()
                .id(UUID.randomUUID()).runId(runId).filePath("/sample.txt")
                .status(PipelineTaskStatus.PENDING_ARBITRATION.name())
                .createdAt(LocalDateTime.now()).updatedAt(LocalDateTime.now())
                .currentAttemptNo(1)
                .organizationOutcome(Map.of("version", 1, "current", "METADATA",
                        "waiting", Map.of("kind", "SOURCE", "source", "qidian", "candidates", 2)))
                .build();
        input = VfsFile.builder().storageNodeId(node).remotePath("/sample.txt").fileName("sample.txt").build();
        lease = new BookTaskExecutionStore.Lease(runId, task.getId(), worker);

        when(runs.lockById(runId)).thenReturn(Optional.of(run));
        when(tasks.lockById(task.getId())).thenReturn(Optional.of(task));
        when(tasks.findByRunIdAndFilePath(runId, "/sample.txt")).thenReturn(Optional.of(task));
        when(tasks.findByRunIdAndStatusIn(eq(runId), any())).thenAnswer(call ->
                PipelineTaskStatus.PENDING_ARBITRATION.name().equals(task.getStatus()) ? List.of(task) : List.of());

        store = new BookTaskExecutionStore(runs, tasks, sources, metadataDecisions, imageDecisions, new ObjectMapper());
        var field = BookTaskExecutionStore.class.getDeclaredField("events");
        field.setAccessible(true);
        field.set(store, events);

        when(jobProvider.getIfAvailable()).thenReturn(jobService);
        handover = new RunResumeHandover(tasks, runService, jobProvider);
        // 真实激活语义：只接受仍在待裁决的任务，执行回调（消费凭据）并推进到 PENDING。
        when(runService.activateRunForResume(any(), any())).thenAnswer(call -> {
            assertThat(task.getStatus()).isEqualTo(PipelineTaskStatus.PENDING_ARBITRATION.name());
            assertThat(call.getArgument(0, UUID.class)).isEqualTo(task.getId());
            @SuppressWarnings("unchecked")
            Consumer<PipelineTask> preparer = call.getArgument(1);
            preparer.accept(task);
            return run;
        });
    }

    // ── 1. 未确认的新等待阶段必须停住 ──────────────────────────────────────

    @Test
    @DisplayName("来源已裁决 → 封面待选；用户没确认封面时执行次数不再增长")
    void anUnconfirmedCoverPhaseDoesNotKeepResuming() {
        userDecidesCurrentPhase();                                   // 用户跳过来源
        assertThat(RunResumeHandover.awaitsResume(task)).isTrue();
        executeWith(round -> pauseAtCover());

        assertThat(handover.drain(runId)).isEqualTo(1);               // 接管一次，走到封面待选
        assertThat(executed.get()).isEqualTo(1);
        assertThat(task.getStatus()).isEqualTo(PipelineTaskStatus.PENDING_ARBITRATION.name());
        assertThat(ResumeCredential.waitingKind(task)).isEqualTo("COVER");
        assertThat(ResumeCredential.idOf(task)).isNull();
        assertThat(RunResumeHandover.awaitsResume(task)).isFalse();

        // 封面未确认：无论再收割多少次，都不能有新的执行
        assertThat(handover.drain(runId)).isZero();
        assertThat(handover.drain(runId)).isZero();
        assertThat(executed.get()).isEqualTo(1);
        assertThat(task.getCurrentAttemptNo()).isEqualTo(2);         // 只多了一次尝试，不再增长
    }

    @Test
    @DisplayName("来源已裁决 → 必填资料待确认；用户没确认资料时执行次数不再增长")
    void anUnconfirmedRequiredFieldPhaseDoesNotKeepResuming() {
        userDecidesCurrentPhase();
        executeWith(round -> pauseAtMissing());

        assertThat(handover.drain(runId)).isEqualTo(1);
        assertThat(executed.get()).isEqualTo(1);
        assertThat(ResumeCredential.waitingKind(task)).isEqualTo("METADATA");
        assertThat(ResumeCredential.idOf(task)).isNull();
        assertThat(RunResumeHandover.awaitsResume(task)).isFalse();

        assertThat(handover.drain(runId)).isZero();
        assertThat(handover.drain(runId)).isZero();
        assertThat(executed.get()).isEqualTo(1);
    }

    // ── 2. 确认当前等待阶段后只恢复一次 ────────────────────────────────────

    @Test
    @DisplayName("封面确认后只恢复一次，之后进入资料待确认就停住")
    void confirmingTheCoverPhaseResumesExactlyOnce() {
        userDecidesCurrentPhase();
        executeWith(round -> {
            if (round == 1) pauseAtCover();
            else pauseAtMissing();                                   // 封面确认后继续到资料确认
        });

        assertThat(handover.drain(runId)).isEqualTo(1);              // 第一轮：来源裁决
        assertThat(executed.get()).isEqualTo(1);
        assertThat(ResumeCredential.waitingKind(task)).isEqualTo("COVER");

        userDecidesCurrentPhase();                                   // 用户在页面上确认封面
        assertThat(RunResumeHandover.awaitsResume(task)).isTrue();
        assertThat(handover.drain(runId)).isEqualTo(1);              // 第二轮：封面裁决
        assertThat(executed.get()).isEqualTo(2);
        assertThat(ResumeCredential.waitingKind(task)).isEqualTo("METADATA");
        assertThat(ResumeCredential.idOf(task)).isNull();

        // 凭据已消费：即使任务又停在待裁决，也不能有第三次
        assertThat(handover.drain(runId)).isZero();
        assertThat(executed.get()).isEqualTo(2);
        assertThat(task.getCurrentAttemptNo()).isEqualTo(3);
    }

    @Test
    @DisplayName("必填资料确认后同样只恢复一次")
    void confirmingTheRequiredFieldsResumesExactlyOnce() {
        userDecidesCurrentPhase();
        executeWith(round -> {
            if (round == 1) pauseAtMissing();
            else pauseAtCover();
        });

        assertThat(handover.drain(runId)).isEqualTo(1);
        userDecidesCurrentPhase();
        assertThat(handover.drain(runId)).isEqualTo(1);
        assertThat(executed.get()).isEqualTo(2);

        assertThat(handover.drain(runId)).isZero();
        assertThat(executed.get()).isEqualTo(2);
    }

    // ── 3. 失效规则本身 ────────────────────────────────────────────────────

    @Test
    @DisplayName("进入下一等待阶段即失效：一次执行都没发生，旧确认也不再是授权")
    void enteringTheNextWaitingPhaseInvalidatesAnUnusedCredential() {
        userDecidesCurrentPhase();
        assertThat(RunResumeHandover.awaitsResume(task)).isTrue();

        store.awaitCover(lease, AssetAssemblyOutcome.AssetArbitrationBatch.of("sample", List.of()));

        assertThat(ResumeCredential.waitingKind(task)).isEqualTo("COVER");
        assertThat(ResumeCredential.idOf(task)).isNull();
        assertThat(RunResumeHandover.awaitsResume(task)).isFalse();
        assertThat(handover.drain(runId)).isZero();
        assertThat(executed.get()).isZero();
    }

    @Test
    @DisplayName("新一次执行开始时（begin）不携带上一阶段的凭据")
    void beginDropsAnyLeftoverCredential() {
        userDecidesCurrentPhase();
        // 激活已把任务推进到 PENDING（真实链路的下一步就是 worker 调 begin）；
        // 这里刻意保留凭据，模拟"接管没消费干净"的残留数据。
        task.setStatus(PipelineTaskStatus.PENDING.name());
        var leaseNow = store.begin(runId, worker, input).orElseThrow();

        assertThat(leaseNow.taskId()).isEqualTo(task.getId());
        assertThat(task.getStatus()).isEqualTo("RUNNING");
        assertThat(ResumeCredential.idOf(task)).isNull();
        assertThat(RunResumeHandover.awaitsResume(task)).isFalse();
    }

    // ── 4. 多轮裁决仍然可以逐轮恢复 ─────────────────────────────────────────

    @Test
    @DisplayName("同一任务连续三轮确认：每轮各恢复一次，不会串轮也不会重复")
    void threeSuccessiveConfirmationsEachResumeOnce() {
        executeWith(round -> pauseAtSource("source-" + round));

        for (int round = 1; round <= 3; round++) {
            userDecidesCurrentPhase();
            assertThat(handover.drain(runId)).isEqualTo(1);
            assertThat(executed.get()).isEqualTo(round);
            assertThat(RunResumeHandover.awaitsResume(task)).isFalse();
        }
        assertThat(task.getCurrentAttemptNo()).isEqualTo(4);
        assertThat(handover.drain(runId)).isZero();
        assertThat(executed.get()).isEqualTo(3);
    }

    // ── 夹具 ──────────────────────────────────────────────────────────────

    /** 真实裁决命令做的事：在当前等待阶段发出续跑凭据（并刷新展示用的"已确认资料"）。 */
    private void userDecidesCurrentPhase() {
        task.setScrapeStatus(ScrapeStatus.ARBITRATION_RESOLVED.name());
        assertThat(ResumeCredential.grant(task)).isTrue();
    }

    /** 每次执行从 begin 开始（真实执行链路的入口），再按轮次停到某个阶段。 */
    private void executeWith(IntConsumer phase) {
        doAnswer(call -> {
            phase.accept(executed.incrementAndGet());
            return null;
        }).when(jobService).executeBookTask(any(), eq(runId));
    }

    /** 执行到封面待选：进入新的等待阶段，凭据必须失效。 */
    private void pauseAtCover() {
        var current = store.begin(runId, worker, input).orElseThrow();
        store.awaitCover(current, AssetAssemblyOutcome.AssetArbitrationBatch.of("sample", List.of()));
    }

    /** 执行到必填资料待确认：进入新的等待阶段，凭据必须失效。 */
    private void pauseAtMissing() {
        var current = store.begin(runId, worker, input).orElseThrow();
        store.awaitMissing(current, List.of(
                new MetadataCompletenessChecker.MissingMetadataField("publisher", "出版社")));
    }

    /** 逐源暂停：执行新起一轮后又停回来源待裁决。 */
    private void pauseAtSource(String sourceId) {
        var current = store.begin(runId, worker, input).orElseThrow();
        store.awaitSource(current, new SourceArbitrationRequest(
                sourceId, "样本题名", "样本作者", 3, new ArrayList<>(List.of("候选一", "候选二"))));
    }
}
