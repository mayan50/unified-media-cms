package com.unifiedmedia.cms.product;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.unifiedmedia.cms.content.BookContentLocation;
import com.unifiedmedia.cms.entity.StorageNode;
import com.unifiedmedia.cms.pipeline.core.Confidence;
import com.unifiedmedia.cms.pipeline.core.FieldValue;
import com.unifiedmedia.cms.pipeline.core.MediaFormat;
import com.unifiedmedia.cms.pipeline.core.VfsFile;
import com.unifiedmedia.cms.pipeline.engine.JobSourceScanner;
import com.unifiedmedia.cms.pipeline.payload.PipelineKeys;
import com.unifiedmedia.cms.plugin.NodeDefaultSettingsService;
import com.unifiedmedia.cms.repository.StorageNodeRepository;
import com.unifiedmedia.cms.service.PipelineJobService;
import com.unifiedmedia.cms.service.SettingsService;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.test.util.ReflectionTestUtils;

import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

/** Reuse and target-output extensions ride the ordinary organizer submission contract. */
class ProductReprocessSubmissionTest {
    private final PipelineJobService jobs = mock(PipelineJobService.class);
    private final StorageNodeRepository nodes = mock(StorageNodeRepository.class);
    private final BookContentLocation locations = mock(BookContentLocation.class);
    private final SettingsService settings = mock(SettingsService.class);
    private final JobSourceScanner scanner = mock(JobSourceScanner.class);
    private final NodeDefaultSettingsService defaults = mock(NodeDefaultSettingsService.class);
    private final FileRecognitionService recognition = mock(FileRecognitionService.class);

    private StorageNode node(String provider) {
        var node = StorageNode.builder().id(UUID.randomUUID()).providerType(provider).build();
        when(nodes.findById(node.getId())).thenReturn(Optional.of(node));
        return node;
    }

    private ProductService service(StorageNode input, StorageNode fallback) {
        when(settings.getSetting(anyString())).thenReturn(Optional.empty());
        when(locations.target()).thenReturn(new BookContentLocation.Target(fallback, "/fixture/default"));
        when(defaults.effective(anyString(), anyMap())).thenAnswer(call -> call.getArgument(1));
        var product = new ProductService(OrganizerTestSources.catalog(), jobs, nodes, locations, settings,
                new ObjectMapper(), scanner, defaults, mock(OrganizerCapabilityService.class));
        ReflectionTestUtils.setField(product, "recognition", recognition);
        return product;
    }

    private VfsFile bookFile(StorageNode input, String path) {
        return VfsFile.builder().storageNodeId(input.getId()).providerType(input.getProviderType())
                .remotePath(path).fileName("book.txt").format(MediaFormat.TXT)
                .contentHash("a".repeat(64)).build();
    }

    @Test
    void reuseFreezesSelectedMetadataAndRedirectsOutputWithoutSourceCalls(@TempDir Path tempRoot) throws Exception {
        var input = node("LOCAL");
        var target = node("LOCAL");
        var outputDir = java.nio.file.Files.createDirectory(tempRoot.resolve("library-b")).toRealPath().toString();
        var file = bookFile(input, "/fixture/input/book.txt");
        when(scanner.scanFiles(input, "/fixture/input")).thenReturn(List.of(file));
        when(recognition.recognize(any())).thenReturn(new FileRecognitionService.Result(
                file.getRemotePath(), "TXT", null, null, file.getContentHash(), List.of(), null, "BOOK", null, null, null));
        var reused = new SelectedMetadata(ReprocessMetadataReuseService.REUSE_SOURCE, null,
                Map.of("title", FieldValue.of("旧书名", Confidence.HIGH)));

        service(input, target).createJob(BuiltInProductCatalog.NOVEL_ORGANIZER_ID,
                new ProductJobRequest("纠错重跑", new ProductJobRequest.StoragePath(input.getId(), "/fixture/input"),
                        Map.of("policyMode", "custom"), Map.of(), List.of(file.getRemotePath()), Map.of(),
                        null, null, new ProductJobRequest.StoragePath(target.getId(), outputDir), "NONE", List.of(), null, reused));

        var plan = org.mockito.ArgumentCaptor.forClass(BookRunConfiguration.Request.class);
        @SuppressWarnings("unchecked") var configs = org.mockito.ArgumentCaptor.forClass(Map.class);
        verify(jobs).submitBookJob(eq("纠错重跑"), eq(input.getId()), eq("/fixture/input"), configs.capture(), plan.capture());
        assertThat(plan.getValue().selected()).isNotNull();
        assertThat(plan.getValue().selected().metadata().fields().get("title").value()).isEqualTo("旧书名");
        assertThat(plan.getValue().sources()).isEmpty();
        assertThat(plan.getValue().internet()).isFalse();
        assertThat(plan.getValue().identityAi()).isFalse();
        assertThat(plan.getValue().outputStorage()).isEqualTo(target.getId());
        assertThat(configs.getValue().get(PipelineKeys.PREFERRED_OUTPUT_STORAGE_NODE_ID)).isEqualTo(target.getId().toString());
        assertThat(configs.getValue().get(PipelineKeys.PREFERRED_OUTPUT_DIRECTORY)).isEqualTo(outputDir);
        // The current file identity is recomputed once; no scraper or AI dependency is invoked here.
        verify(recognition).recognize(any());
    }

    @Test
    void outputWithoutReuseKeepsOrdinaryPlanAndNoSelectedSnapshot(@TempDir Path tempRoot) throws Exception {
        var input = node("LOCAL");
        var target = node("LOCAL");
        var outputDir = java.nio.file.Files.createDirectory(tempRoot.resolve("library-b2")).toRealPath().toString();
        when(scanner.scanFiles(input, "/fixture/input")).thenReturn(List.of(bookFile(input, "/fixture/input/book.txt")));

        service(input, target).createJob(BuiltInProductCatalog.NOVEL_ORGANIZER_ID,
                new ProductJobRequest("换库重跑", new ProductJobRequest.StoragePath(input.getId(), "/fixture/input"),
                        Map.of("policyMode", "custom", "analysis.ai", false, "metadata.jjwxc", false, "metadata.douban", false),
                        Map.of(), null, Map.of(), null, null,
                        new ProductJobRequest.StoragePath(target.getId(), outputDir), "NONE", List.of(), null, null));

        var plan = org.mockito.ArgumentCaptor.forClass(BookRunConfiguration.Request.class);
        verify(jobs).submitBookJob(anyString(), any(), anyString(), anyMap(), plan.capture());
        assertThat(plan.getValue().selected()).isNull();
        assertThat(plan.getValue().outputStorage()).isEqualTo(target.getId());
        verifyNoInteractions(recognition);
    }

    @Test
    void reuseRequiresASingleSelectedFile() {
        var input = node("LOCAL");
        var target = node("LOCAL");
        when(scanner.scanFiles(input, "/fixture/input")).thenReturn(List.of(
                bookFile(input, "/fixture/input/a.txt"), bookFile(input, "/fixture/input/b.txt")));
        var reused = new SelectedMetadata(ReprocessMetadataReuseService.REUSE_SOURCE, null,
                Map.of("title", FieldValue.of("旧书名", Confidence.HIGH)));

        assertThatThrownBy(() -> service(input, target).createJob(BuiltInProductCatalog.NOVEL_ORGANIZER_ID,
                new ProductJobRequest("多文件", new ProductJobRequest.StoragePath(input.getId(), "/fixture/input"),
                        Map.of(), Map.of(), null, Map.of(), null, null, null, "NONE", List.of(), null, reused)))
                .hasMessageContaining("单个文件");
    }

    @Test
    void reuseIsRefusedWhenSamePathBytesNoLongerMatchTheGrantHash() {
        var input = node("LOCAL");
        var target = node("LOCAL");
        String replacedHash = "z".repeat(64);
        var replaced = VfsFile.builder().storageNodeId(input.getId()).providerType(input.getProviderType())
                .remotePath("/fixture/input/book.txt").fileName("book.txt").format(MediaFormat.TXT)
                .contentHash(replacedHash).build();
        when(scanner.scanFiles(input, "/fixture/input")).thenReturn(List.of(replaced));
        when(recognition.recognize(any())).thenReturn(new FileRecognitionService.Result(
                replaced.getRemotePath(), "TXT", null, null, replacedHash, List.of(), null, "BOOK", null, null, null));
        var reused = new SelectedMetadata(ReprocessMetadataReuseService.REUSE_SOURCE, null,
                Map.of("title", FieldValue.of("旧书名", Confidence.HIGH)));

        assertThatThrownBy(() -> service(input, target).createJob(BuiltInProductCatalog.NOVEL_ORGANIZER_ID,
                new ProductJobRequest("换字节重跑", new ProductJobRequest.StoragePath(input.getId(), "/fixture/input"),
                        Map.of("policyMode", "custom"), Map.of(), List.of(replaced.getRemotePath()), Map.of(),
                        null, null, null, "NONE", List.of(), null, reused, "a".repeat(64))))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("原文件内容已变化");
        verifyNoInteractions(jobs);
    }

    @Test
    void reuseAndScraperChoiceAreMutuallyExclusive() {
        var reused = new SelectedMetadata(ReprocessMetadataReuseService.REUSE_SOURCE, null,
                Map.of("title", FieldValue.of("旧书名", Confidence.HIGH)));
        assertThatThrownBy(() -> new ProductJobRequest("冲突",
                new ProductJobRequest.StoragePath(UUID.randomUUID(), "/in"), Map.of(), Map.of(), null, Map.of(),
                null, UUID.randomUUID(), null, "NONE", List.of(), null, reused))
                .isInstanceOf(IllegalArgumentException.class);
    }
}
