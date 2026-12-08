package com.unifiedmedia.cms.product;

import com.unifiedmedia.cms.entity.AssetContentVersion;
import com.unifiedmedia.cms.entity.BookWorkMetadata;
import com.unifiedmedia.cms.entity.Category;
import com.unifiedmedia.cms.entity.PipelineRun;
import com.unifiedmedia.cms.entity.PipelineTask;
import com.unifiedmedia.cms.entity.Tag;
import com.unifiedmedia.cms.pipeline.core.FieldValue;
import com.unifiedmedia.cms.repository.AssetRepository;
import com.unifiedmedia.cms.repository.BookWorkMetadataRepository;
import com.unifiedmedia.cms.repository.PipelineRunRepository;
import com.unifiedmedia.cms.repository.PipelineTaskRepository;
import org.junit.jupiter.api.Test;
import org.springframework.web.server.ResponseStatusException;

import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/** Mapping guards for wrong-library correction: persisted work -> allowlisted selected metadata. */
class ReprocessMetadataReuseServiceTest {
    private final PipelineTaskRepository tasks = mock(PipelineTaskRepository.class);
    private final BookWorkMetadataRepository workMetadata = mock(BookWorkMetadataRepository.class);
    private final AssetRepository assets = mock(AssetRepository.class);
    private final PipelineRunRepository runs = mock(PipelineRunRepository.class);
    private final ReprocessMetadataReuseService service =
            new ReprocessMetadataReuseService(tasks, workMetadata, assets, runs);

    private BookWorkMetadata sampleWork(UUID assetId) {
        var work = new BookWorkMetadata();
        work.setAssetId(assetId);
        work.setTitle("旧库书名");
        work.setSummary("旧库简介");
        work.setAuthors(new java.util.ArrayList<>(List.of("作者甲")));
        work.setTranslator("译者乙");
        work.setContributors(new java.util.ArrayList<>(List.of(new AssetContentVersion.Contributor("编者丙", "EDITOR"))));
        work.setPublisher("出版社丁");
        work.setIsbn("9787000000000");
        work.setPages(321);
        var tag = new Tag(); tag.setName("标签一");
        work.setTags(new java.util.LinkedHashSet<>(Set.of(tag)));
        var category = new Category(); category.setName("分类一");
        work.setCategories(new java.util.LinkedHashSet<>(Set.of(category)));
        work.setExternalIdentifiers(new java.util.ArrayList<>(List.of(
                new AssetContentVersion.Identifier("douban", "db-1", "https://example.test/d", java.util.Map.of()))));
        work.setLockedFields(new java.util.LinkedHashSet<>(Set.of("title", "tags")));
        return work;
    }

    private static final String INPUT_HASH = "f".repeat(64);

    private PipelineTask task(UUID id, UUID assetId, String status) {
        var task = new PipelineTask();
        task.setId(id);
        task.setAssetId(assetId);
        task.setStatus(status);
        task.setFilePath("/fixture/input/book.txt");
        task.setInputContentHash(INPUT_HASH);
        return task;
    }

    @Test
    void successfulTaskMapsPersistedWorkAndKeepsManualLocks() {
        var taskId = UUID.randomUUID(); var assetId = UUID.randomUUID();
        when(tasks.findById(taskId)).thenReturn(Optional.of(task(taskId, assetId, "SUCCESS")));
        when(assets.findMediaTypeById(assetId)).thenReturn(Optional.of("BOOK"));
        when(workMetadata.findById(assetId)).thenReturn(Optional.of(sampleWork(assetId)));

        var availability = service.describe("task", taskId);
        assertThat(availability.available()).isTrue();

        var grant = service.require("task", taskId);
        assertThat(grant.sourceFilePath()).isEqualTo("/fixture/input/book.txt");
        // The grant pins the exact bytes the bibliography was built from, so a same-path
        // replacement before submit can be refused instead of silently re-bound.
        assertThat(grant.expectedContentHash()).isEqualTo(INPUT_HASH);
        var selected = grant.metadata();
        assertThat(selected.source()).isEqualTo(ReprocessMetadataReuseService.REUSE_SOURCE);
        assertThat(selected.externalId()).isNull();
        assertThat(selected.fields()).containsKeys("title", "summary", "author", "creators", "tags",
                "categories", "externalIds", "publisher", "isbn", "translator", "pages");
        assertThat(selected.fields().get("title").locked()).isTrue();
        assertThat(selected.fields().get("title").value()).isEqualTo("旧库书名");
        assertThat(selected.fields().get("summary").locked()).isFalse();
        assertThat(selected.fields().get("tags").locked()).isTrue();
        assertThat((Iterable<?>) selected.fields().get("creators").value())
                .anyMatch(item -> item.toString().contains("编者丙"));
        // The selected-metadata channel cannot carry managed cover binaries.
        assertThat(selected.fields()).doesNotContainKey("coverUrl");
    }

    @Test
    void lockedEmptyValuesAreExplicitResultsWhileUnlockedBlanksStayOmitted() {
        var taskId = UUID.randomUUID(); var assetId = UUID.randomUUID();
        var work = sampleWork(assetId);
        // Manually cleared-and-locked: blank summary, empty tag/category/alias sets.
        work.setSummary("  ");
        work.setTags(new java.util.LinkedHashSet<>());
        work.setCategories(new java.util.LinkedHashSet<>());
        work.setAliases(new java.util.ArrayList<>());
        work.setLockedFields(new java.util.LinkedHashSet<>(Set.of("title", "tags", "summary", "categories", "aliases")));
        when(tasks.findById(taskId)).thenReturn(Optional.of(task(taskId, assetId, "SUCCESS")));
        when(assets.findMediaTypeById(assetId)).thenReturn(Optional.of("BOOK"));
        when(workMetadata.findById(assetId)).thenReturn(Optional.of(work));

        var fields = service.require("task", taskId).metadata().fields();

        // Explicit human emptiness travels as a locked empty value, not as "no data".
        assertThat(fields.get("summary").locked()).isTrue();
        assertThat(fields.get("summary").value()).isEqualTo("");
        assertThat(fields.get("tags").locked()).isTrue();
        assertThat((Iterable<?>) fields.get("tags").value()).isEmpty();
        assertThat(fields.get("categories").locked()).isTrue();
        assertThat((Iterable<?>) fields.get("categories").value()).isEmpty();
        assertThat(fields.get("aliases").locked()).isTrue();
        assertThat((Iterable<?>) fields.get("aliases").value()).isEmpty();
        // Non-empty locked values keep their old behaviour.
        assertThat(fields.get("title").locked()).isTrue();
        assertThat(fields.get("title").value()).isEqualTo("旧库书名");
    }

    @Test
    void unlockedBlankValuesAreOmittedSoExtractionCanStillFillThem() {
        var taskId = UUID.randomUUID(); var assetId = UUID.randomUUID();
        var work = sampleWork(assetId);
        work.setSummary(null);
        work.setTags(new java.util.LinkedHashSet<>());
        work.setCategories(new java.util.LinkedHashSet<>());
        work.setAliases(new java.util.ArrayList<>());
        work.setLockedFields(new java.util.LinkedHashSet<>(Set.of("title")));
        when(tasks.findById(taskId)).thenReturn(Optional.of(task(taskId, assetId, "SUCCESS")));
        when(assets.findMediaTypeById(assetId)).thenReturn(Optional.of("BOOK"));
        when(workMetadata.findById(assetId)).thenReturn(Optional.of(work));

        var fields = service.require("task", taskId).metadata().fields();
        assertThat(fields).doesNotContainKey("summary");
        assertThat(fields).doesNotContainKey("tags");
        assertThat(fields).doesNotContainKey("categories");
        assertThat(fields).doesNotContainKey("aliases");
    }

    @Test
    void failedTaskWithoutWorkIsUnavailableAndRequireIsExplicit() {
        var taskId = UUID.randomUUID();
        when(tasks.findById(taskId)).thenReturn(Optional.of(task(taskId, null, "FAILED")));
        var availability = service.describe("task", taskId);
        assertThat(availability.available()).isFalse();
        assertThat(availability.reason()).contains("成功整理成果");
        assertThatThrownBy(() -> service.require("task", taskId))
                .isInstanceOf(ResponseStatusException.class);
    }

    @Test
    void runReuseRequiresExactlyOneReusableWork() {
        var runId = UUID.randomUUID();
        when(tasks.findByRunIdOrderByCreatedAtAsc(runId)).thenReturn(List.of(
                task(UUID.randomUUID(), UUID.randomUUID(), "SUCCESS"),
                task(UUID.randomUUID(), UUID.randomUUID(), "WARN")));
        var availability = service.describe("run", runId);
        assertThat(availability.available()).isFalse();
        assertThat(availability.reason()).contains("具体任务");
    }

    @Test
    void runGrantNamesTheSingleReusableSourceFile() {
        var runId = UUID.randomUUID();
        var assetId = UUID.randomUUID();
        var only = task(UUID.randomUUID(), assetId, "SUCCESS");
        only.setRunId(runId);
        when(tasks.findByRunIdOrderByCreatedAtAsc(runId)).thenReturn(List.of(only));
        when(assets.findMediaTypeById(assetId)).thenReturn(Optional.of("BOOK"));
        when(workMetadata.findById(assetId)).thenReturn(Optional.of(sampleWork(assetId)));

        var grant = service.require("run", runId);
        assertThat(grant.sourceFilePath()).isEqualTo("/fixture/input/book.txt");
        assertThat(grant.expectedContentHash()).isEqualTo(INPUT_HASH);
        assertThat(grant.metadata().fields().get("title").value()).isEqualTo("旧库书名");
    }

    @Test
    void runWithOneSuccessOneFailureStillRefusesRunLevelReuseBecauseTheBatchCoveredTwoFiles() {
        var runId = UUID.randomUUID();
        var assetId = UUID.randomUUID();
        var ok = task(UUID.randomUUID(), assetId, "SUCCESS");
        ok.setRunId(runId);
        var failed = task(UUID.randomUUID(), null, "FAILED");
        failed.setRunId(runId);
        failed.setFilePath("/fixture/input/other.txt");
        when(tasks.findByRunIdOrderByCreatedAtAsc(runId)).thenReturn(List.of(ok, failed));

        // Even with exactly one reusable work, a multi-file batch run never offers single-file reuse.
        var availability = service.describe("run", runId);
        assertThat(availability.available()).isFalse();
        assertThat(availability.reason()).contains("具体任务");
        assertThatThrownBy(() -> service.require("run", runId))
                .isInstanceOf(ResponseStatusException.class);
        // The successful task itself remains a valid single-file reuse entry point.
        when(tasks.findById(ok.getId())).thenReturn(Optional.of(ok));
        when(assets.findMediaTypeById(assetId)).thenReturn(Optional.of("BOOK"));
        when(workMetadata.findById(assetId)).thenReturn(Optional.of(sampleWork(assetId)));
        assertThat(service.require("task", ok.getId()).expectedContentHash()).isEqualTo(INPUT_HASH);
    }

    @Test
    void cancelledTwoFileBatchWithOnlyOneTaskRowStillRefusesRunLevelReuseByFrozenScope() {
        // 边界二：第一份完成、第二份尚未建任务就取消 —— 任务行只有一个，但提交期冻结的是两份输入。
        // 运行级复用必须按冻结范围拒绝，不能被“只剩一个成功任务”的表象绕过。
        var runId = UUID.randomUUID();
        var assetId = UUID.randomUUID();
        var only = task(UUID.randomUUID(), assetId, "SUCCESS");
        only.setRunId(runId);
        when(tasks.findByRunIdOrderByCreatedAtAsc(runId)).thenReturn(List.of(only));
        var run = new PipelineRun();
        run.setJobConfigsSnapshot(java.util.Map.of(SelectedOrganizerInputs.KEY, List.of(
                java.util.Map.of("path", "/fixture/input/book.txt", "name", "book.txt", "format", "TXT"),
                java.util.Map.of("path", "/fixture/input/other.txt", "name", "other.txt", "format", "TXT"))));
        when(runs.findById(runId)).thenReturn(Optional.of(run));

        var availability = service.describe("run", runId);
        assertThat(availability.available()).isFalse();
        assertThat(availability.reason()).contains("具体任务");
        assertThatThrownBy(() -> service.require("run", runId))
                .isInstanceOf(ResponseStatusException.class);
        // The single finished task remains the legitimate single-file reuse entry point.
        when(tasks.findById(only.getId())).thenReturn(Optional.of(only));
        when(assets.findMediaTypeById(assetId)).thenReturn(Optional.of("BOOK"));
        when(workMetadata.findById(assetId)).thenReturn(Optional.of(sampleWork(assetId)));
        assertThat(service.require("task", only.getId()).sourceFilePath())
                .isEqualTo("/fixture/input/book.txt");
    }

    @Test
    void nonBookWorkCannotReuse() {
        var taskId = UUID.randomUUID(); var assetId = UUID.randomUUID();
        when(tasks.findById(taskId)).thenReturn(Optional.of(task(taskId, assetId, "SUCCESS")));
        when(assets.findMediaTypeById(assetId)).thenReturn(Optional.of("VIDEO"));
        assertThat(service.describe("task", taskId).available()).isFalse();
    }
}
