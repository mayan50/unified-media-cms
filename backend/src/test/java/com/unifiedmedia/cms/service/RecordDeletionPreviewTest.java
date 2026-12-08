package com.unifiedmedia.cms.service;

import com.unifiedmedia.cms.repository.AssetContentVersionRepository;
import com.unifiedmedia.cms.repository.AssetFileRepository;
import com.unifiedmedia.cms.repository.AssetRepository;
import com.unifiedmedia.cms.content.BookContentService;
import com.unifiedmedia.cms.content.BookWorkGroupService;
import com.unifiedmedia.cms.content.TaskImageStagingService;
import com.unifiedmedia.cms.entity.PipelineRun;
import com.unifiedmedia.cms.entity.PipelineRunStatus;
import com.unifiedmedia.cms.entity.PipelineTask;
import com.unifiedmedia.cms.pipeline.run.RunHistoryDeletionService;
import com.unifiedmedia.cms.pipeline.storage.StorageAdapterRegistry;
import com.unifiedmedia.cms.pipeline.spi.TemporaryFileService;
import com.unifiedmedia.cms.repository.PipelineRunRepository;
import com.unifiedmedia.cms.repository.PipelineTaskNodeLogRepository;
import com.unifiedmedia.cms.repository.PipelineTaskRepository;
import com.unifiedmedia.cms.repository.StorageNodeRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;
import org.springframework.web.server.ResponseStatusException;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 删除预览的阻塞分类计数与删除守卫单元测试（纯 Mockito）。
 * 前端 RecordDeletionDialog 的 blocker 分类完全依赖这里的
 * runActive/unstarted/running/arbitration 计数；同时锁定修复语义：
 * PENDING 孤儿存在时 history-only 删除仍被守卫拦截，孤儿显式结束
 * （CANCELLED）后同范围删除放行且不触碰成果/原件通道。
 */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class RecordDeletionPreviewTest {

    @Mock private PipelineRunRepository runs;
    @Mock private PipelineTaskRepository tasks;
    @Mock private PipelineTaskNodeLogRepository logs;
    @Mock private AssetRepository assets;
    @Mock private AssetContentVersionRepository versions;
    @Mock private AssetFileRepository managedFiles;
    @Mock private StorageNodeRepository nodes;
    @Mock private AssetService assetService;
    @Mock private BookContentService content;
    @Mock private TaskImageStagingService images;
    @Mock private BookWorkGroupService workGroups;
    @Mock private RunHistoryDeletionService history;
    @Mock private StorageAdapterRegistry adapters;
    @Mock private TemporaryFileService temporary;

    private RecordDeletionService service;
    private final UUID jobId = UUID.randomUUID();
    private final UUID runId = UUID.randomUUID();

    @BeforeEach
    void setUp() {
        service = new RecordDeletionService(runs, tasks, logs, assets, versions, managedFiles,
                nodes, assetService, content, images, workGroups, history, adapters, temporary);
    }

    private PipelineRun run(PipelineRunStatus status) {
        return PipelineRun.builder().id(runId).jobId(jobId).status(status).build();
    }

    private PipelineTask task(String status) {
        return PipelineTask.builder().id(UUID.randomUUID()).jobId(jobId).runId(runId)
                .filePath("/books/" + status + ".epub").status(status).build();
    }

    private void stubRunTarget(PipelineRun run, List<PipelineTask> children) {
        when(runs.findJobIdById(runId)).thenReturn(Optional.of(jobId));
        when(runs.findById(runId)).thenReturn(Optional.of(run));
        when(runs.lockJobForUpdate(jobId)).thenReturn(Optional.of(jobId));
        when(runs.lockById(runId)).thenReturn(Optional.of(run));
        when(tasks.findByRunIdOrderByCreatedAtAsc(runId)).thenReturn(children);
        when(tasks.lockByRunIdOrderById(runId)).thenReturn(children);
    }

    @Test
    @DisplayName("FAILED Run + PENDING 孤儿 + WARN 兄弟：unstarted=1 且 runActive=false（删除入口的结束场景）")
    void failedRunOrphanCounts() {
        stubRunTarget(run(PipelineRunStatus.FAILED),
                List.of(task("PENDING"), task("WARN"), task("WARN")));

        var preview = service.preview("run", runId);

        assertThat(preview.runId()).isEqualTo(runId);
        assertThat(preview.runStatus()).isEqualTo("FAILED");
        assertThat(preview.runActive()).isFalse();
        assertThat(preview.unstartedTaskCount()).isEqualTo(1);
        assertThat(preview.runningTaskCount()).isZero();
        assertThat(preview.arbitrationTaskCount()).isZero();
        assertThat(preview.taskCount()).isEqualTo(3);
        assertThat(preview.token()).hasSize(64); // SHA-256 hex
    }

    @Test
    @DisplayName("RUNNING Run + RUNNING/QUEUED 子项：runActive=true，running/unstarted 分别计数")
    void activeRunCounts() {
        stubRunTarget(run(PipelineRunStatus.RUNNING),
                List.of(task("RUNNING"), task("QUEUED")));

        var preview = service.preview("run", runId);

        assertThat(preview.runActive()).isTrue();
        assertThat(preview.runningTaskCount()).isEqualTo(1);
        assertThat(preview.unstartedTaskCount()).isEqualTo(1);
    }

    @Test
    @DisplayName("PENDING_ARBITRATION Run：arbitration 计数 > 0 且 runActive=false（引导走取消运行）")
    void arbitrationRunCounts() {
        stubRunTarget(run(PipelineRunStatus.PENDING_ARBITRATION),
                List.of(task("PENDING_ARBITRATION"), task("PENDING_ARBITRATION"),
                        task("PENDING_ARBITRATION"), task("WARN")));

        var preview = service.preview("run", runId);

        assertThat(preview.runActive()).isFalse();
        assertThat(preview.arbitrationTaskCount()).isEqualTo(3);
        assertThat(preview.unstartedTaskCount()).isZero();
        assertThat(preview.runningTaskCount()).isZero();
    }

    @Test
    @DisplayName("同一目标重复预览 token 稳定（新计数字段不参与身份摘要，不破坏既有令牌语义）")
    void tokenStableAcrossPreviews() {
        stubRunTarget(run(PipelineRunStatus.FAILED), List.of(task("PENDING")));

        String first = service.preview("run", runId).token();
        String second = service.preview("run", runId).token();

        assertThat(second).isEqualTo(first);
    }

    @Test
    @DisplayName("守卫：PENDING 孤儿仍在时，即便只删历史也 409 拦截（不靠弱化守卫放行删除）")
    void deleteBlockedWhileOrphanPending() {
        stubRunTarget(run(PipelineRunStatus.FAILED), List.of(task("PENDING"), task("WARN")));
        String token = service.preview("run", runId).token();

        assertThatThrownBy(() -> service.delete("run", runId,
                new RecordDeletionService.Selection(token, true, "NONE", false)))
                .isInstanceOf(ResponseStatusException.class)
                .hasMessageContaining("尚未结束");

        verify(history, never()).delete(any());
        verify(assetService, never()).deleteAsset(any());
    }

    @Test
    @DisplayName("守卫：PENDING_ARBITRATION 未取消时，history-only 删除同样 409（API 不得绕过弹窗的取消前置）")
    void deleteBlockedWhileArbitrationOpen() {
        stubRunTarget(run(PipelineRunStatus.PENDING_ARBITRATION),
                List.of(task("PENDING_ARBITRATION"), task("PENDING_ARBITRATION"), task("WARN")));
        String token = service.preview("run", runId).token();

        assertThatThrownBy(() -> service.delete("run", runId,
                new RecordDeletionService.Selection(token, true, "NONE", false)))
                .isInstanceOf(ResponseStatusException.class)
                .hasMessageContaining("尚未结束");

        verify(history, never()).delete(any());
        verify(assetService, never()).deleteAsset(any());
    }

    @Test
    @DisplayName("待裁决运行取消收敛（全部 CANCELLED）后：history-only 删除放行，成果/原件通道零调用")
    void deleteUnblockedAfterArbitrationCancelled() {
        stubRunTarget(run(PipelineRunStatus.CANCELLED),
                List.of(task("CANCELLED"), task("CANCELLED"), task("WARN")));
        String token = service.preview("run", runId).token();

        var result = service.delete("run", runId,
                new RecordDeletionService.Selection(token, true, "NONE", false));

        assertThat(result.completed()).isTrue();
        assertThat(result.originalsDeleted()).isZero();
        verify(history).delete(runId);
        verify(assetService, never()).deleteAsset(any());
        verify(adapters, never()).getAdapter(any());
    }

    @Test
    @DisplayName("孤儿显式结束（CANCELLED）后：history-only 删除放行，仅走历史清理，成果/原件通道零调用")
    void deleteUnblockedAfterTerminationTouchesOnlyHistory() {
        stubRunTarget(run(PipelineRunStatus.FAILED),
                List.of(task("CANCELLED"), task("WARN")));
        String token = service.preview("run", runId).token();

        var result = service.delete("run", runId,
                new RecordDeletionService.Selection(token, true, "NONE", false));

        assertThat(result.completed()).isTrue();
        assertThat(result.originalsDeleted()).isZero();
        verify(history).delete(runId);
        verify(assetService, never()).deleteAsset(any());
        verify(content, never()).removeVersion(any(), any());
        verify(adapters, never()).getAdapter(any());
    }

    @Test
    @DisplayName("task  kind 预览只统计该单任务（兄弟任务不进入计数与令牌身份）")
    void taskKindPreviewIsolatedToSingleTask() {
        PipelineTask orphan = task("PENDING");
        PipelineTask sibling = task("WARN");
        UUID taskId = orphan.getId();
        when(tasks.findRunJobLocatorById(taskId)).thenReturn(Optional.of(
                new PipelineTaskRepository.RunJobLocator() {
                    @Override public UUID getRunId() { return runId; }
                    @Override public UUID getJobId() { return jobId; }
                }));
        when(runs.findJobIdById(runId)).thenReturn(Optional.of(jobId));
        when(runs.findById(runId)).thenReturn(Optional.of(run(PipelineRunStatus.FAILED)));
        when(tasks.findByRunIdOrderByCreatedAtAsc(runId)).thenReturn(List.of(orphan, sibling));

        var preview = service.preview("task", taskId);

        assertThat(preview.taskCount()).isEqualTo(1);
        assertThat(preview.unstartedTaskCount()).isEqualTo(1);
        assertThat(preview.originalNames()).hasSize(1);
    }
}
