package com.unifiedmedia.cms.service;

import com.unifiedmedia.cms.dto.PipelineJobResponse;
import com.unifiedmedia.cms.entity.PipelineJob;
import com.unifiedmedia.cms.entity.PipelineRun;
import com.unifiedmedia.cms.entity.PipelineRunStatus;
import com.unifiedmedia.cms.entity.PipelineTask;
import com.unifiedmedia.cms.pipeline.core.Confidence;
import com.unifiedmedia.cms.pipeline.core.FieldValue;
import com.unifiedmedia.cms.pipeline.payload.PipelineKeys;
import com.unifiedmedia.cms.product.BuiltInProductCatalog;
import com.unifiedmedia.cms.product.ProductJobRequest;
import com.unifiedmedia.cms.product.ProductService;
import com.unifiedmedia.cms.product.ReprocessMetadataReuseService;
import com.unifiedmedia.cms.product.SelectedMetadata;
import com.unifiedmedia.cms.product.SelectedOrganizerInputs;
import com.unifiedmedia.cms.repository.PipelineJobRepository;
import com.unifiedmedia.cms.repository.PipelineRunRepository;
import com.unifiedmedia.cms.repository.PipelineTaskRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.web.server.ResponseStatusException;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;

/** Wrong-library correction extends the existing reprocessing entry, never bypasses its guards. */
class RecordReprocessingServiceTest {
    private static final String EXPECTED_HASH = "c".repeat(64);
    private final PipelineRunRepository runs = mock(PipelineRunRepository.class);
    private final PipelineTaskRepository tasks = mock(PipelineTaskRepository.class);
    private final PipelineJobRepository jobs = mock(PipelineJobRepository.class);
    private final ProductService product = mock(ProductService.class);
    private final PipelineJobService execution = mock(PipelineJobService.class);
    private final ReprocessMetadataReuseService reuseService = mock(ReprocessMetadataReuseService.class);
    private RecordReprocessingService service;

    private UUID runId, jobId, taskId, nodeId;
    private PipelineRun run;
    private PipelineTask task;
    private PipelineJob oldJob;

    @BeforeEach
    void setUp() {
        service = new RecordReprocessingService(runs, tasks, jobs, product, execution, reuseService,
                mock(com.unifiedmedia.cms.product.BookArchiveCorrection.class));
        runId = UUID.randomUUID(); jobId = UUID.randomUUID(); taskId = UUID.randomUUID(); nodeId = UUID.randomUUID();
        run = PipelineRun.builder().jobId(jobId).status(PipelineRunStatus.SUCCESS)
                .inputStorageNodeIdSnapshot(nodeId).inputPathSnapshot("/fixture/input/book.txt")
                .jobConfigsSnapshot(new LinkedHashMap<>(Map.of(PipelineKeys.PRODUCT_ID,
                        BuiltInProductCatalog.NOVEL_ORGANIZER_ID))).build();
        task = new PipelineTask(); task.setId(taskId); task.setRunId(runId); task.setFilePath("/fixture/input/book.txt");
        when(runs.findJobIdById(runId)).thenReturn(Optional.of(jobId));
        when(runs.lockJobForUpdate(jobId)).thenReturn(Optional.of(jobId));
        when(runs.lockById(runId)).thenReturn(Optional.of(run));
        when(tasks.findRunJobLocatorById(taskId)).thenReturn(Optional.of(
                new PipelineTaskRepository.RunJobLocator() {
                    @Override public UUID getRunId() { return runId; }
                    @Override public UUID getJobId() { return jobId; }
                }));
        when(tasks.lockById(taskId)).thenReturn(Optional.of(task));
        oldJob = PipelineJob.builder().name("原整理").jobConfigs(new LinkedHashMap<>()).build();
        when(jobs.findById(any())).thenReturn(Optional.of(oldJob));
        var createdRun = mock(PipelineRun.class);
        when(createdRun.getId()).thenReturn(UUID.randomUUID());
        when(createdRun.getStatus()).thenReturn(PipelineRunStatus.QUEUED);
        when(execution.startRun(any())).thenReturn(createdRun);
    }

    private PipelineJob createdJob;

    private void stubCreateJob() {
        when(product.createJob(eq(BuiltInProductCatalog.NOVEL_ORGANIZER_ID), any())).thenAnswer(invocation -> {
            var request = invocation.getArgument(1, ProductJobRequest.class);
            var job = PipelineJob.builder().name(request.name()).jobConfigs(new LinkedHashMap<>()).build();
            // Mirror ProductService's single-file freeze so the service's snapshot handling is observable.
            if (request.selectedPaths() != null)
                job.getJobConfigs().put(SelectedOrganizerInputs.KEY,
                        request.selectedPaths().stream().map(path -> Map.of("path", path)).toList());
            job.setId(UUID.randomUUID());
            createdJob = job;
            when(jobs.findById(job.getId())).thenReturn(Optional.of(job));
            return PipelineJobResponse.from(job, Map.of(), Map.of());
        });
    }

    @Test
    void legacyCallWithoutBodyStillDefaultsTargetAndNeverReuses() {
        stubCreateJob();
        service.start("task", taskId);
        var request = captureRequest();
        assertThat(request.output()).isNull();
        assertThat(request.reuseMetadata()).isNull();
        verify(reuseService, never()).require(any(), any());
        assertThat(freshConfigs()).containsEntry("product.fullReprocess", true);
    }

    @Test
    void targetOutputAndReuseRideTheExistingSubmission() {
        stubCreateJob();
        var target = new ProductJobRequest.StoragePath(UUID.randomUUID(), "/lib/b");
        var reused = new SelectedMetadata(ReprocessMetadataReuseService.REUSE_SOURCE, null,
                Map.of("title", FieldValue.of("旧书名", Confidence.HIGH)));
        when(reuseService.require("task", taskId))
                .thenReturn(new ReprocessMetadataReuseService.ReuseGrant(reused, "/fixture/input/book.txt", EXPECTED_HASH));

        service.start("task", taskId, new RecordReprocessingService.Request(target, true));

        var request = captureRequest();
        assertThat(request.output()).isEqualTo(target);
        assertThat(request.reuseMetadata()).isSameAs(reused);
        assertThat(request.input()).isEqualTo(new ProductJobRequest.StoragePath(nodeId, "/fixture/input/book.txt"));
        // The single source file re-enters through the ordinary selected-inputs channel,
        // so ProductService performs the real single-file validation and freezes that scope.
        assertThat(request.selectedPaths()).containsExactly("/fixture/input/book.txt");
        assertThat(request.expectedReuseContentHash()).isEqualTo(EXPECTED_HASH);
        verify(execution).startRun(any());
    }

    @Test
    void runReuseFreezesTheSingleFileInsteadOfReplayingTheOldRunScope() {
        stubCreateJob();
        run.getJobConfigsSnapshot().put(SelectedOrganizerInputs.KEY, List.of(
                Map.of("path", "/fixture/input/book.txt"), Map.of("path", "/fixture/input/other.txt")));
        var reused = new SelectedMetadata(ReprocessMetadataReuseService.REUSE_SOURCE, null,
                Map.of("title", FieldValue.locked("旧书名", Confidence.HIGH)));
        when(reuseService.require("run", runId))
                .thenReturn(new ReprocessMetadataReuseService.ReuseGrant(reused, "/fixture/input/book.txt", EXPECTED_HASH));

        service.start("run", runId, new RecordReprocessingService.Request(null, true));

        var request = captureRequest();
        assertThat(request.selectedPaths()).containsExactly("/fixture/input/book.txt");
        assertThat(request.reuseMetadata()).isSameAs(reused);
        assertThat(request.expectedReuseContentHash()).isEqualTo(EXPECTED_HASH);
        // The old multi-file snapshot must not overwrite the freshly validated single-file freeze.
        assertThat(createdJob.getJobConfigs().get(SelectedOrganizerInputs.KEY))
                .asInstanceOf(org.assertj.core.api.InstanceOfAssertFactories.LIST)
                .hasSize(1);
        assertThat(freshConfigs()).containsEntry("product.fullReprocess", true);
    }

    @Test
    void runReprocessingKeepsFrozenFileSelectionAndReusesOnlyWhenAsked() {
        stubCreateJob();
        run.getJobConfigsSnapshot().put(SelectedOrganizerInputs.KEY, List.of(Map.of("path", "/fixture/input/book.txt")));
        service.start("run", runId, new RecordReprocessingService.Request(null, false));
        assertThat(freshConfigs()).containsKey(SelectedOrganizerInputs.KEY);
        verify(reuseService, never()).require(any(), any());
    }

    @Test
    void activeRunIsRejectedBeforeAnyJobIsCreated() {
        run.setStatus(PipelineRunStatus.RUNNING);
        assertThatThrownBy(() -> service.start("task", taskId))
                .isInstanceOf(ResponseStatusException.class);
        verify(product, never()).createJob(anyString(), any());
        verify(execution, never()).startRun(any());
    }

    @Test
    void nonOrganizerRecordsUseTheirOriginalEntry() {
        run.setJobConfigsSnapshot(new LinkedHashMap<>(Map.of(PipelineKeys.PRODUCT_ID, "book-conversion")));
        assertThatThrownBy(() -> service.start("task", taskId))
                .isInstanceOf(ResponseStatusException.class)
                .hasMessageContaining("原处理入口");
    }

    @Test
    void reuseRefusalStopsTheWholeReprocessing() {
        when(reuseService.require("task", taskId))
                .thenThrow(new ResponseStatusException(org.springframework.http.HttpStatus.BAD_REQUEST, "该任务没有成功整理成果"));
        assertThatThrownBy(() -> service.start("task", taskId,
                new RecordReprocessingService.Request(null, true)))
                .isInstanceOf(ResponseStatusException.class);
        verify(product, never()).createJob(anyString(), any());
    }

    private ProductJobRequest captureRequest() {
        var captor = ArgumentCaptor.forClass(ProductJobRequest.class);
        verify(product).createJob(eq(BuiltInProductCatalog.NOVEL_ORGANIZER_ID), captor.capture());
        return captor.getValue();
    }

    private Map<String, Object> freshConfigs() {
        return (createdJob != null ? createdJob : oldJob).getJobConfigs();
    }
}
