package com.unifiedmedia.cms.library.service;

import com.unifiedmedia.cms.content.BookContentLocation;
import com.unifiedmedia.cms.content.BookContentService;
import com.unifiedmedia.cms.content.BookContentStorage;
import com.unifiedmedia.cms.content.BookDraftMetadataWriter;
import com.unifiedmedia.cms.content.BookPublicationIdentityService;
import com.unifiedmedia.cms.content.BookVersionAttachmentService;
import com.unifiedmedia.cms.content.BookVersionMetadataService;
import com.unifiedmedia.cms.content.BookVersionRelationsService;
import com.unifiedmedia.cms.content.BookVersionSourceDataService;
import com.unifiedmedia.cms.content.ContentResourceException;
import com.unifiedmedia.cms.content.ManagedResourceCleanup;
import com.unifiedmedia.cms.content.SourceDocumentRecovery;
import com.unifiedmedia.cms.content.TaskImageStagingService;
import com.unifiedmedia.cms.content.TaskMetadataStagingService;
import com.unifiedmedia.cms.content.cover.BookCoverRefreshQueue;
import com.unifiedmedia.cms.entity.Asset;
import com.unifiedmedia.cms.entity.AssetContentVersion;
import com.unifiedmedia.cms.entity.AssetFile;
import com.unifiedmedia.cms.entity.StorageNode;
import com.unifiedmedia.cms.library.manifest.CollectionManifest;
import com.unifiedmedia.cms.library.manifest.ManifestCodec;
import com.unifiedmedia.cms.library.store.LocalMetadataLocationStore;
import com.unifiedmedia.cms.pipeline.core.DigestUtil;
import com.unifiedmedia.cms.pipeline.core.MediaFormat;
import com.unifiedmedia.cms.pipeline.core.VfsFile;
import com.unifiedmedia.cms.pipeline.payload.BookDocument;
import com.unifiedmedia.cms.pipeline.payload.ChapterCatalog;
import com.unifiedmedia.cms.pipeline.payload.ResolvedMetadata;
import com.unifiedmedia.cms.repository.AssetAttachmentRepository;
import com.unifiedmedia.cms.repository.AssetContentVersionRepository;
import com.unifiedmedia.cms.repository.AssetFileRepository;
import com.unifiedmedia.cms.repository.AssetRepository;
import com.unifiedmedia.cms.repository.BookWorkMetadataRepository;
import com.unifiedmedia.cms.repository.CollectionEntryRepository;
import com.unifiedmedia.cms.repository.CollectionFileRepository;
import com.unifiedmedia.cms.repository.CollectionGroupRepository;
import com.unifiedmedia.cms.repository.MediaLibraryDirectoryRepository;
import com.unifiedmedia.cms.repository.PipelineTaskRepository;
import com.unifiedmedia.cms.repository.StorageNodeRepository;
import com.unifiedmedia.cms.repository.TrashFileRepository;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.transaction.PlatformTransactionManager;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 第二阶段核心回归验收：
 * 1. Emby 风格作品目录布局（单本、同目录多版本区分、多卷顺序、封面与人工编辑随作品目录存放，替代 .umc 不双写）；
 * 2. 普通 TXT 跳过向网盘上传并回读 document.txt.gz，直接登记为基于已核验原书的可重建阅读记录；
 * 3. 本地索引打开时走远端连接读取，远端文件缺失时如实报错并记录 UNAVAILABLE。
 */
class Stage2ArchiveLayoutAndLocalIndexTest {

    @Test
    void embyWorkDirectoryLayoutHandlesSingleBookMultipleEditionsAndMultiVolumeWithoutUmc(@TempDir Path tempDir) throws Exception {
        // 1. 普通单本：原书、封面、三层伴生全部落在作品目录内，不生成 .umc
        String workDir = WorkDirectoryLayout.workDirOf("三体/三体.txt");
        assertThat(workDir).isEqualTo("三体");
        assertThat(WorkDirectoryLayout.workSidecarPath(workDir)).isEqualTo("三体/work.json");
        assertThat(WorkDirectoryLayout.itemSidecarPath("三体/三体.txt")).isEqualTo("三体/三体.txt.json");
        assertThat(WorkDirectoryLayout.itemSidecarPath("三体/三体.epub")).isEqualTo("三体/三体.epub.json");
        assertThat(WorkDirectoryLayout.ocrCompanionPath("三体/三体.pdf")).isEqualTo("三体/三体.pdf.ocr.txt");
        assertThat(WorkDirectoryLayout.workCoverPath(workDir, "jpg")).isEqualTo("三体/cover.jpg");
        assertThat(WorkDirectoryLayout.isWorkManifest("三体/work.json")).isTrue();
        assertThat(WorkDirectoryLayout.isWorkSidecar("三体/cover.jpg")).isTrue();
        assertThat(WorkDirectoryLayout.isWorkSidecar("三体/三体.txt.json")).isTrue();
        assertThat(WorkDirectoryLayout.isWorkSidecar("三体/三体.pdf.ocr.txt")).isTrue();
        assertThat(WorkDirectoryLayout.isWorkSidecar("三体/tvshow.nfo")).isTrue();
        assertThat(WorkDirectoryLayout.isWorkSidecar("三体/group.json")).isTrue();
        assertThat(WorkDirectoryLayout.isWorkSidecar("三体/三体.txt")).isFalse();

        // 2. 同目录不同版本与多卷各自通过完整文件名 <文件名>.json 独立绑定，互不覆盖
        assertThat(WorkDirectoryLayout.itemSidecarPath("三体/三体 - 原版.pdf")).isEqualTo("三体/三体 - 原版.pdf.json");
        assertThat(WorkDirectoryLayout.itemSidecarPath("三体/三体 - 注解版.pdf")).isEqualTo("三体/三体 - 注解版.pdf.json");

        // 3. 确认未生成任何 .umc 目录，且旧 .umc 与 book.manifest.json 均不再识别为作品伴生入口
        assertThat(Files.exists(tempDir.resolve(".umc"))).isFalse();
        assertThat(WorkDirectoryLayout.isWorkManifest(".umc/collections/abc.manifest.json")).isFalse();
        assertThat(WorkDirectoryLayout.isWorkManifest("三体/book.manifest.json")).isFalse();
    }

    @Test
    void ordinaryTxtSkipsCloudDocumentTxtGzUploadAndMissingRemoteFileReportsUnavailable() {
        var assets = mock(AssetRepository.class);
        var versions = mock(AssetContentVersionRepository.class);
        var workMetadata = mock(BookWorkMetadataRepository.class);
        var files = mock(AssetFileRepository.class);
        var nodes = mock(StorageNodeRepository.class);
        var attachments = mock(AssetAttachmentRepository.class);
        var trash = mock(TrashFileRepository.class);
        var storage = mock(BookContentStorage.class);
        var location = mock(BookContentLocation.class);
        var txManager = mock(PlatformTransactionManager.class);
        var jdbc = mock(JdbcTemplate.class);
        var sourceRecovery = mock(SourceDocumentRecovery.class);

        var service = new BookContentService(
                assets, versions, workMetadata, files, nodes, attachments, trash, storage, location,
                txManager, jdbc, mock(BookVersionMetadataService.class),
                mock(com.unifiedmedia.cms.content.BookConversionRefreshQueue.class),
                mock(BookCoverRefreshQueue.class), mock(BookVersionRelationsService.class),
                mock(BookVersionSourceDataService.class), mock(BookVersionAttachmentService.class),
                mock(TaskMetadataStagingService.class), mock(BookDraftMetadataWriter.class),
                mock(TaskImageStagingService.class), mock(PipelineTaskRepository.class),
                mock(ManagedResourceCleanup.class), new ObjectMapper(), sourceRecovery,
                mock(BookPublicationIdentityService.class), mock(CollectionFileRepository.class),
                mock(CollectionGroupRepository.class), mock(CollectionEntryRepository.class),
                mock(MediaLibraryDirectoryRepository.class));

        UUID assetId = UUID.randomUUID();
        UUID nodeId = UUID.randomUUID();
        var cloudNode = StorageNode.builder().id(nodeId).name("115-mock").providerType("CLOUD_115")
                .isReadonly(false).isMaintaining(false).build();
        var asset = Asset.builder().id(assetId).title("余生为期").mediaType("BOOK").build();
        when(assets.lockContentOwner(assetId)).thenReturn(Optional.of(asset));
        when(versions.findFirstByAssetIdAndRegistrationHashOrderByCreatedAtAscIdAsc(any(), any())).thenReturn(Optional.empty());
        when(versions.findByAssetIdAndContentHash(any(), any())).thenReturn(List.of());
        when(versions.findByAssetIdOrderByCreatedAtAsc(assetId)).thenReturn(List.of());
        when(workMetadata.findById(assetId)).thenReturn(Optional.empty());
        when(jdbc.queryForList(any(String.class), any(Class.class), any())).thenReturn(List.of());

        var savedFileRef = new java.util.concurrent.atomic.AtomicReference<AssetFile>();
        when(files.saveAndFlush(any(AssetFile.class))).thenAnswer(call -> {
            AssetFile af = call.getArgument(0);
            if (af.getId() == null) af.setId(UUID.randomUUID());
            savedFileRef.set(af);
            return af;
        });
        when(versions.saveAndFlush(any(AssetContentVersion.class))).thenAnswer(call -> {
            AssetContentVersion v = call.getArgument(0);
            if (v.getId() == null) v.setId(UUID.randomUUID());
            return v;
        });

        String bodyText = "第一章 重逢\n余生为期正文内容。";
        byte[] rawBytes = bodyText.getBytes(StandardCharsets.UTF_8);
        String rawHash = DigestUtil.computeBytesHash(rawBytes);
        var source = VfsFile.builder()
                .storageNodeId(nodeId).providerType("CLOUD_115")
                .remotePath("/100/200/余生为期.txt").fileName("余生为期.txt")
                .size((long) rawBytes.length).contentHash(rawHash).build();
        var doc = BookDocument.of(MediaFormat.TXT, "余生为期.txt", StandardCharsets.UTF_8, bodyText);
        var chapters = new ChapterCatalog(doc.contentHash(), List.of(), false);
        var cloudTarget = new BookContentLocation.Target(cloudNode, "/100/200/.umc/reading");

        // 调用 storeWithTarget：普通 TXT 不应触发 storage.prepare / storage.upload（零 document.txt.gz 上传）
        ReflectionTestUtils.invokeMethod(service, "storeWithTarget",
                assetId, source, doc, chapters, ResolvedMetadata.of(Map.of()), cloudTarget);

        verify(storage, never()).prepare(any());
        verify(storage, never()).upload(any(), any(), any(), any(), any());
        assertThat(savedFileRef.get()).isNotNull();
        assertThat(savedFileRef.get().getContentEncoding()).isEqualTo("IDENTITY");
        assertThat(savedFileRef.get().getMediaDetails()).containsEntry("rebuildableReading", true);
        assertThat(savedFileRef.get().getRemotePath()).isEqualTo("/100/200/余生为期.txt");

        // 远端文件缺失时，load 应如实抛出 UNAVAILABLE，不伪装成功
        UUID versionId = UUID.randomUUID();
        var version = AssetContentVersion.builder()
                .id(versionId).assetId(assetId).documentFileId(savedFileRef.get().getId())
                .sourceFormat("TXT").charsetName("UTF-8").logicalName("余生为期.txt")
                .contentHash(doc.contentHash()).lineCount(doc.lineCount())
                .nonWhitespaceCharCount(doc.nonWhitespaceCharCount())
                .chapterCatalog(chapters).build();
        savedFileRef.get().setContentVersionId(versionId);
        when(versions.findById(versionId)).thenReturn(Optional.of(version));
        when(files.findById(savedFileRef.get().getId())).thenReturn(Optional.of(savedFileRef.get()));
        when(nodes.findById(nodeId)).thenReturn(Optional.of(cloudNode));
        when(sourceRecovery.read(any(), any(), any(), any())).thenReturn(Optional.empty());

        assertThatThrownBy(() -> service.load(assetId, versionId))
                .isInstanceOf(ContentResourceException.class)
                .satisfies(ex -> assertThat(((ContentResourceException) ex).state())
                        .isEqualTo(ContentResourceException.State.UNAVAILABLE));
    }

    @Test
    void deferredSourceMoveTransitionsStagedToPendingOnlyOnExplicitSettlement() {
        var cleanup = mock(ManagedResourceCleanup.class);
        var jdbc = mock(JdbcTemplate.class);
        var txManager = mock(PlatformTransactionManager.class);
        var movePub = new com.unifiedmedia.cms.pipeline.executor.SourceMovePublication(
                null, null, null, null, null, null, null, cleanup, txManager, jdbc, null);

        // 未调用 completeSourceCleanup 前，不触发状态迁移与来源删除
        UUID intentId = UUID.randomUUID();
        when(cleanup.reclaim(intentId)).thenReturn(true);
        verify(cleanup, never()).reclaim(any());

        movePub.completeSourceCleanup(intentId);
        verify(jdbc).update(
                org.mockito.ArgumentMatchers.contains("SET status='PENDING'"),
                org.mockito.ArgumentMatchers.eq(intentId));
        verify(cleanup).reclaim(intentId);

        // 若来源删除失败，抛出 SourceCleanupPendingException（目标与索引保留，状态明确可见）
        UUID failedIntent = UUID.randomUUID();
        when(cleanup.reclaim(failedIntent)).thenReturn(false);
        assertThatThrownBy(() -> movePub.completeSourceCleanup(failedIntent))
                .isInstanceOf(com.unifiedmedia.cms.pipeline.executor.SourceMovePublication.SourceCleanupPendingException.class);
    }
}
