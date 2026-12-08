package com.unifiedmedia.cms.library;

import com.unifiedmedia.cms.entity.*;
import com.unifiedmedia.cms.library.service.LibraryPublicationIndexer;
import com.unifiedmedia.cms.product.BookTaskPublicationWorkflow;
import com.unifiedmedia.cms.repository.*;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.*;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;

/**
 * 库内归属冲突回归（步骤二 四段归组 / 步骤六 重复执行）。
 * <p>
 * collection_files.asset_file_id 全局唯一，一个物理文件只能属于一个库内作品。
 * 当同一文件先按单本入库、随后又被声明为某作品的分段时，必须给出可执行的归属提示，
 * 不能让唯一约束冲突退化成“保存处理记录失败，请重试”这种无法定位的摘要。
 */
class LibraryRegroupConflictTest {

    private static final String HASH = "a".repeat(64);

    private record Fixture(LibraryPublicationIndexer indexer, CollectionFileRepository links,
                           CollectionGroupRepository groups, UUID assetId, UUID versionId, UUID groupId,
                           UUID assetFileId, UUID otherGroupId, UUID nodeId) {
    }

    @Test
    void rejectsAFileAlreadyLinkedToAnotherLibraryWork() {
        var f = fixture();

        assertThatThrownBy(() -> f.indexer().register(f.assetId(), f.versionId(), plan(f.nodeId())))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("已归入库内作品「溪畔札记」")
                // 指引必须可执行：不得再指向不存在的“解除归属”入口
                .hasMessageContaining("当前不支持在已入库作品之间搬移归属")
                .hasMessageContaining("可改用未归入库内的文件")
                .hasMessageNotContaining("解除该作品的归属");
        verify(f.links(), never()).save(any(CollectionFile.class));
    }

    @Test
    void linksAFreshFileWithoutComplaint() {
        var f = fixture();
        when(f.links().findByAssetFileId(f.assetFileId())).thenReturn(Optional.empty());

        assertThat(f.indexer().register(f.assetId(), f.versionId(), plan(f.nodeId()))).contains(f.groupId());

        var saved = org.mockito.ArgumentCaptor.forClass(CollectionFile.class);
        verify(f.links()).save(saved.capture());
        assertThat(saved.getValue().getAssetFileId()).isEqualTo(f.assetFileId());
        assertThat(saved.getValue().getGroupId()).isEqualTo(f.groupId());
        assertThat(saved.getValue().getFileRole()).isEqualTo("FORMAL_MEDIA");
        assertThat(saved.getValue().getContentSha256()).isEqualTo(HASH);
    }

    private Fixture fixture() {
        UUID nodeId = UUID.randomUUID(), libraryId = UUID.randomUUID(), assetId = UUID.randomUUID();
        UUID versionId = UUID.randomUUID(), groupId = UUID.randomUUID();
        UUID entryId = UUID.randomUUID(), assetFileId = UUID.randomUUID(), otherGroupId = UUID.randomUUID();

        var directories = mock(MediaLibraryDirectoryRepository.class);
        var libraries = mock(MediaLibraryRepository.class);
        var groups = mock(CollectionGroupRepository.class);
        var entries = mock(CollectionEntryRepository.class);
        var links = mock(CollectionFileRepository.class);
        var assets = mock(AssetRepository.class);
        var versions = mock(AssetContentVersionRepository.class);
        var files = mock(AssetFileRepository.class);

        var indexer = mock(LibraryPublicationIndexer.class, CALLS_REAL_METHODS);
        ReflectionTestUtils.setField(indexer, "directories", directories);
        ReflectionTestUtils.setField(indexer, "libraries", libraries);
        ReflectionTestUtils.setField(indexer, "groups", groups);
        ReflectionTestUtils.setField(indexer, "entries", entries);
        ReflectionTestUtils.setField(indexer, "links", links);
        ReflectionTestUtils.setField(indexer, "assets", assets);
        ReflectionTestUtils.setField(indexer, "versions", versions);
        ReflectionTestUtils.setField(indexer, "files", files);

        when(directories.findByStorageNodeId(nodeId)).thenReturn(List.of(MediaLibraryDirectory.builder()
                .id(UUID.randomUUID()).libraryId(libraryId).storageNodeId(nodeId)
                .rootPath("/content").role("MEDIA_FORMAL").build()));
        when(libraries.findById(libraryId)).thenReturn(Optional.of(MediaLibrary.builder()
                .id(libraryId).name("验收库").allowedMediaTypes(List.of("BOOK")).build()));

        var version = mock(AssetContentVersion.class);
        when(version.getAssetId()).thenReturn(assetId);
        when(version.getSourceFormat()).thenReturn("TXT");
        when(version.getRegistrationHash()).thenReturn("reg-1");
        when(version.getAuthors()).thenReturn(List.of("蓝汐"));
        when(version.getTags()).thenReturn(Set.of());
        when(version.getCategories()).thenReturn(Set.of());
        when(versions.findById(versionId)).thenReturn(Optional.of(version));
        when(assets.findById(assetId)).thenReturn(Optional.of(Asset.builder().id(assetId).title("溪畔札记").build()));

        var assetFile = AssetFile.builder().id(assetFileId).assetId(assetId).storageNodeId(nodeId)
                .remotePath("/content/《溪畔札记》第1部分.txt").fileName("《溪畔札记》第1部分.txt")
                .contentVersionId(versionId).contentHash(HASH)
                .mediaDetails(new HashMap<>(Map.of("assetRole", "ORIGINAL_SOURCE"))).build();
        when(files.findByAssetId(assetId)).thenReturn(List.of(assetFile));

        var group = CollectionGroup.builder().id(groupId).libraryId(libraryId).assetId(assetId)
                .groupKey("body-reg-1-TXT").title("溪畔札记").status("ACTIVE")
                .adoptedMetadata(new LinkedHashMap<>()).versionTraits(new LinkedHashMap<>()).build();
        when(groups.findByLibraryIdAndGroupKey(eq(libraryId), anyString())).thenReturn(Optional.of(group));
        when(groups.findById(otherGroupId)).thenReturn(Optional.of(CollectionGroup.builder()
                .id(otherGroupId).libraryId(libraryId).assetId(assetId).title("溪畔札记").build()));

        var entry = CollectionEntry.builder().id(entryId).groupId(groupId).sourceKey("document")
                .displayName("溪畔札记").position(0).build();
        when(entries.findByGroupIdAndSourceKey(groupId, "document")).thenReturn(Optional.of(entry));

        when(links.findByGroupIdOrderByPositionAsc(groupId)).thenReturn(List.of());
        when(links.findByAssetFileId(assetFileId)).thenReturn(Optional.of(CollectionFile.builder()
                .id(UUID.randomUUID()).groupId(otherGroupId).entryId(UUID.randomUUID())
                .assetFileId(assetFileId).contentSha256(HASH).fileRole("FORMAL_MEDIA").position(0).build()));

        return new Fixture(indexer, links, groups, assetId, versionId, groupId, assetFileId, otherGroupId, nodeId);
    }

    private static BookTaskPublicationWorkflow.Plan plan(UUID nodeId) {
        return new BookTaskPublicationWorkflow.Plan(List.of(),
                mock(com.unifiedmedia.cms.pipeline.core.PublicationPolicy.class),
                nodeId, "/content", Map.of());
    }
}
