package com.unifiedmedia.cms.library;

import com.unifiedmedia.cms.entity.Asset;
import com.unifiedmedia.cms.entity.AssetContentVersion;
import com.unifiedmedia.cms.entity.AssetFile;
import com.unifiedmedia.cms.entity.CollectionEntry;
import com.unifiedmedia.cms.entity.CollectionFile;
import com.unifiedmedia.cms.entity.CollectionGroup;
import com.unifiedmedia.cms.entity.MediaLibrary;
import com.unifiedmedia.cms.entity.MediaLibraryDirectory;
import com.unifiedmedia.cms.library.service.LibraryPublicationIndexer;
import com.unifiedmedia.cms.product.BookTaskPublicationWorkflow;
import com.unifiedmedia.cms.repository.AssetContentVersionRepository;
import com.unifiedmedia.cms.repository.AssetFileRepository;
import com.unifiedmedia.cms.repository.AssetRepository;
import com.unifiedmedia.cms.repository.CollectionEntryRepository;
import com.unifiedmedia.cms.repository.CollectionFileRepository;
import com.unifiedmedia.cms.repository.CollectionGroupRepository;
import com.unifiedmedia.cms.repository.MediaLibraryDirectoryRepository;
import com.unifiedmedia.cms.repository.MediaLibraryRepository;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 库媒体类型不再是入库硬门槛的登记链路回归（REQ-LIBRARY-01 2026-11-17 第二节）。
 *
 * <p>旧实现 LibraryPublicationIndexer 在库 allowedMediaTypes 不含 BOOK 时直接返回 empty，
 * 造成“文件写进视频库目录、库内却没有作品记录”的半成功。本测试用 TXT 图书整理进
 * 仅声明 VIDEO 的库，验证：
 * <ol>
 *   <li>登记正常完成并返回库内作品组；</li>
 *   <li>作品组挂在 VIDEO 库名下，但 sourceSnapshot.mediaType 仍是 BOOK——资料自身类型不被改写；</li>
 *   <li>Asset/AssetContentVersion 没有任何保存动作，识别结果保持真实；</li>
 *   <li>collection_files 正式落账，浏览层因此能在目标库找到该作品。</li>
 * </ol>
 */
class LibraryPublicationTypeFlexibilityTest {

    private static final String HASH = "b".repeat(64);

    @Test
    void txtBookRegistersIntoVideoOnlyLibraryWithoutRewritingItsMediaType() {
        UUID nodeId = UUID.randomUUID();
        UUID videoLibraryId = UUID.randomUUID();
        UUID assetId = UUID.randomUUID();
        UUID versionId = UUID.randomUUID();
        UUID groupId = UUID.randomUUID();
        UUID entryId = UUID.randomUUID();
        UUID assetFileId = UUID.randomUUID();

        var directories = mock(MediaLibraryDirectoryRepository.class);
        var libraries = mock(MediaLibraryRepository.class);
        var groups = mock(CollectionGroupRepository.class);
        var entries = mock(CollectionEntryRepository.class);
        var links = mock(CollectionFileRepository.class);
        var assets = mock(AssetRepository.class);
        var versions = mock(AssetContentVersionRepository.class);
        var files = mock(AssetFileRepository.class);

        var indexer = mock(LibraryPublicationIndexer.class, org.mockito.Mockito.CALLS_REAL_METHODS);
        ReflectionTestUtils.setField(indexer, "directories", directories);
        ReflectionTestUtils.setField(indexer, "libraries", libraries);
        ReflectionTestUtils.setField(indexer, "groups", groups);
        ReflectionTestUtils.setField(indexer, "entries", entries);
        ReflectionTestUtils.setField(indexer, "links", links);
        ReflectionTestUtils.setField(indexer, "assets", assets);
        ReflectionTestUtils.setField(indexer, "versions", versions);
        ReflectionTestUtils.setField(indexer, "files", files);
        ReflectionTestUtils.setField(indexer, "attachments",
                mock(com.unifiedmedia.cms.repository.AssetAttachmentRepository.class));
        ReflectionTestUtils.setField(indexer, "metadata",
                mock(com.unifiedmedia.cms.library.service.CollectionMetadataService.class));
        ReflectionTestUtils.setField(indexer, "adapters",
                mock(com.unifiedmedia.cms.pipeline.storage.StorageAdapterRegistry.class));
        ReflectionTestUtils.setField(indexer, "temporary",
                mock(com.unifiedmedia.cms.pipeline.spi.TemporaryFileService.class));
        ReflectionTestUtils.setField(indexer, "jdbc", mock(org.springframework.jdbc.core.JdbcTemplate.class));

        when(directories.findByStorageNodeId(nodeId)).thenReturn(List.of(MediaLibraryDirectory.builder()
                .id(UUID.randomUUID()).libraryId(videoLibraryId).storageNodeId(nodeId)
                .rootPath("/content").role("MEDIA_FORMAL").build()));
        // 目标库只声明 VIDEO：旧门槛会在此直接返回 empty。
        when(libraries.findById(videoLibraryId)).thenReturn(Optional.of(MediaLibrary.builder()
                .id(videoLibraryId).name("二号视频库").allowedMediaTypes(List.of("VIDEO")).build()));

        var version = mock(AssetContentVersion.class);
        when(version.getAssetId()).thenReturn(assetId);
        when(version.getSourceFormat()).thenReturn("TXT");
        when(version.getRegistrationHash()).thenReturn("reg-video-1");
        when(version.getAuthors()).thenReturn(List.of("蓝汐"));
        when(version.getTags()).thenReturn(java.util.Set.of());
        when(version.getCategories()).thenReturn(java.util.Set.of());
        when(versions.findById(versionId)).thenReturn(Optional.of(version));
        when(assets.findById(assetId)).thenReturn(Optional.of(
                Asset.builder().id(assetId).title("溪畔札记").mediaType("BOOK").build()));

        when(files.findByAssetId(assetId)).thenReturn(List.of(AssetFile.builder()
                .id(assetFileId).assetId(assetId).storageNodeId(nodeId)
                .remotePath("/content/《溪畔札记》.txt").fileName("《溪畔札记》.txt")
                .contentVersionId(versionId).contentHash(HASH)
                .mediaDetails(new HashMap<>(Map.of("assetRole", "ORIGINAL_SOURCE"))).build()));

        // 新建作品组路径：捕获组与落账，断言它们真实挂在 VIDEO 库下且类型保持 BOOK。
        when(groups.findByLibraryIdAndGroupKey(eq(videoLibraryId), anyString())).thenReturn(Optional.empty());
        when(groups.save(any(CollectionGroup.class))).thenAnswer(invocation -> {
            CollectionGroup saved = invocation.getArgument(0);
            ReflectionTestUtils.setField(saved, "id", groupId);
            return saved;
        });
        when(entries.findByGroupIdAndSourceKey(groupId, "document")).thenReturn(Optional.empty());
        when(entries.save(any(CollectionEntry.class))).thenAnswer(invocation -> {
            CollectionEntry saved = invocation.getArgument(0);
            ReflectionTestUtils.setField(saved, "id", entryId);
            return saved;
        });
        when(links.findByGroupIdOrderByPositionAsc(groupId)).thenReturn(List.of());
        when(links.findByAssetFileId(assetFileId)).thenReturn(Optional.empty());

        Optional<UUID> result = indexer.register(assetId, versionId,
                new BookTaskPublicationWorkflow.Plan(List.of(),
                        mock(com.unifiedmedia.cms.pipeline.core.PublicationPolicy.class),
                        nodeId, "/content", Map.of()));

        assertThat(result).as("VIDEO 类型库不得再拒绝 TXT 图书登记").contains(groupId);

        var groupCapture = org.mockito.ArgumentCaptor.forClass(CollectionGroup.class);
        verify(groups).save(groupCapture.capture());
        CollectionGroup savedGroup = groupCapture.getValue();
        assertThat(savedGroup.getLibraryId()).isEqualTo(videoLibraryId);
        assertThat(savedGroup.getSourceSnapshot()).containsEntry("mediaType", "BOOK");
        assertThat(savedGroup.getSourceSnapshot()).containsEntry("origin", "organizer");

        var linkCapture = org.mockito.ArgumentCaptor.forClass(CollectionFile.class);
        verify(links).save(linkCapture.capture());
        assertThat(linkCapture.getValue().getGroupId()).isEqualTo(groupId);
        assertThat(linkCapture.getValue().getAssetFileId()).isEqualTo(assetFileId);
        assertThat(linkCapture.getValue().getFileRole()).isEqualTo("FORMAL_MEDIA");

        // 资料自身媒体类型与识别结果保持真实：登记过程不回写 Asset/Version。
        verify(assets, never()).save(any());
        verify(versions, never()).save(any());
    }
}
