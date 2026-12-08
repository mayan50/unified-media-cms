package com.unifiedmedia.cms.service;

import com.unifiedmedia.cms.entity.PipelineRun;
import com.unifiedmedia.cms.entity.PipelineRunStatus;
import com.unifiedmedia.cms.entity.PipelineSourceArbitration;
import com.unifiedmedia.cms.entity.PipelineTask;
import com.unifiedmedia.cms.pipeline.core.PipelineTaskStatus;
import com.unifiedmedia.cms.pipeline.core.ScrapeStatus;
import com.unifiedmedia.cms.repository.AssetRepository;
import com.unifiedmedia.cms.repository.BookDetailRepository;
import com.unifiedmedia.cms.repository.PipelineRunRepository;
import com.unifiedmedia.cms.repository.PipelineSourceArbitrationRepository;
import com.unifiedmedia.cms.repository.PipelineTaskRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.Mock;
import org.mockito.MockitoAnnotations;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * skip 命令与恢复派发的交接契约：裁决提交时必须在<b>同一命令</b>里发出续跑凭据，
 * 且凭据绑定当时真正等待的阶段（来源待裁决）。否则提交后派发一旦撞上 Run 正在执行，
 * 恢复请求就无处可查，只能靠用户反复点继续。
 */
class SourceArbitrationSkipHandoverTest {

    @Mock private PipelineSourceArbitrationRepository sourceArbitrationRepository;
    @Mock private PipelineTaskRepository taskRepository;
    @Mock private PipelineRunRepository runRepository;
    @Mock private AssetRepository assetRepository;
    @Mock private BookDetailRepository bookDetailRepository;

    private SourceArbitrationCommandService service;

    private final UUID taskId = UUID.randomUUID();
    private final UUID jobId = UUID.randomUUID();
    private final UUID runId = UUID.randomUUID();

    @BeforeEach
    void setUp() {
        MockitoAnnotations.openMocks(this);
        service = new SourceArbitrationCommandService(sourceArbitrationRepository, taskRepository,
                runRepository, assetRepository, bookDetailRepository,
                org.mockito.Mockito.mock(com.unifiedmedia.cms.pipeline.mapper.AssetDraftMapper.class),
                org.mockito.Mockito.mock(com.unifiedmedia.cms.pipeline.mapper.MediaDetailDraftMapper.class),
                org.mockito.Mockito.mock(com.unifiedmedia.cms.pipeline.sync.AssetSyncService.class),
                org.mockito.Mockito.mock(com.unifiedmedia.cms.content.BookVersionDraftService.class),
                org.mockito.Mockito.mock(com.unifiedmedia.cms.content.TaskMetadataStagingService.class),
                org.mockito.Mockito.mock(com.unifiedmedia.cms.content.TaskImageStagingService.class),
                org.mockito.Mockito.mock(com.unifiedmedia.cms.product.BookMetadataCheckpointStore.class));
    }

    @Test
    void skippingTheCurrentSourceLeavesADurableResumeRequest() {
        var fixture = fixture();
        var result = service.skipCurrentSource(taskId, "qidian");

        assertThat(result.skippedSource()).isEqualTo("qidian");
        assertThat(result.runId()).isEqualTo(runId);
        assertThat(fixture.row().getStatus()).isEqualTo(PipelineSourceArbitration.STATUS_SKIPPED);
        // 任务仍停在待裁决（语义不变），但已持有绑定"来源待裁决"的续跑凭据
        assertThat(fixture.task().getStatus()).isEqualTo(PipelineTaskStatus.PENDING_ARBITRATION.name());
        assertThat(fixture.task().getScrapeStatus()).isEqualTo(ScrapeStatus.ARBITRATION_RESOLVED.name());
        assertThat(ResumeCredential.idOf(fixture.task())).isNotBlank();
        assertThat(ResumeCredential.waitingKind(fixture.task())).isEqualTo("SOURCE");
        assertThat(RunResumeHandover.awaitsResume(fixture.task())).isTrue();
        verify(taskRepository).save(fixture.task());
    }

    @Test
    void skippingAllSourcesAlsoLeavesTheSameResumeRequest() {
        var fixture = fixture();
        service.skipAllSources(taskId);

        assertThat(fixture.row().getStatus()).isEqualTo(PipelineSourceArbitration.STATUS_SKIPPED);
        assertThat(fixture.task().getScrapeStatus()).isEqualTo(ScrapeStatus.ARBITRATION_RESOLVED.name());
        assertThat(ResumeCredential.idOf(fixture.task())).isNotBlank();
        assertThat(RunResumeHandover.awaitsResume(fixture.task())).isTrue();
    }

    private record Fixture(PipelineTask task, PipelineSourceArbitration row) {}

    private Fixture fixture() {
        var task = PipelineTask.builder()
                .id(taskId).jobId(jobId).runId(runId)
                .status(PipelineTaskStatus.PENDING_ARBITRATION.name())
                .scrapeStatus(ScrapeStatus.MULTI_RESULT.name())
                .organizationOutcome(java.util.Map.of("waiting",
                        java.util.Map.of("kind", "SOURCE", "source", "qidian", "candidates", 2)))
                .build();
        var run = PipelineRun.builder()
                .id(runId).jobId(jobId)
                .status(PipelineRunStatus.PENDING_ARBITRATION)
                .build();
        when(taskRepository.findById(taskId)).thenReturn(Optional.of(task));
        when(runRepository.lockJobForUpdate(jobId)).thenReturn(Optional.of(jobId));
        when(runRepository.lockById(runId)).thenReturn(Optional.of(run));
        when(taskRepository.lockById(taskId)).thenReturn(Optional.of(task));
        var row = PipelineSourceArbitration.builder()
                .id(UUID.randomUUID()).taskId(taskId).runId(runId)
                .sourceId("qidian").status(PipelineSourceArbitration.STATUS_PENDING)
                .build();
        when(sourceArbitrationRepository.findByTaskIdAndStatus(taskId, PipelineSourceArbitration.STATUS_PENDING))
                .thenReturn(List.of(row));
        when(sourceArbitrationRepository.save(any())).thenAnswer(call -> call.getArgument(0));
        return new Fixture(task, row);
    }
}
