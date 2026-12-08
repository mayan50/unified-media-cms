package com.unifiedmedia.cms.library.service;

import com.unifiedmedia.cms.entity.MediaLibrary;
import com.unifiedmedia.cms.entity.StorageNode;
import com.unifiedmedia.cms.library.dto.LibraryViews.LibraryView;
import com.unifiedmedia.cms.library.store.LibraryStoreFactory;
import com.unifiedmedia.cms.library.store.MetadataLocationStore;
import com.unifiedmedia.cms.repository.MediaLibraryDirectoryRepository;
import com.unifiedmedia.cms.repository.MediaLibraryRepository;
import com.unifiedmedia.cms.repository.StorageNodeRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.test.util.ReflectionTestUtils;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import com.unifiedmedia.cms.repository.CollectionGroupRepository;
import com.unifiedmedia.cms.repository.LibraryScanJobRepository;
import com.unifiedmedia.cms.library.store.LibraryCacheCoordinator;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 普通建库不再让用户填写资料目录或选择缓存方式（REQ-LIBRARY-01 2026-11-19）。
 *
 * <p>契约：新建请求不带 localMetadataRoot / retention 时，系统在受控基目录下生成每库唯一托管位置，
 * 默认长期保存（cache/ 与 formal/ 同级）；旧客户端显式传入的目录、旧库已保存的目录继续按原值生效，
 * 既不在建库时二次创建 formal/，也不读取缓存方式做任何迁移。纯 Mockito＋临时目录，不启 Spring。
 */
class LibraryDefaultMetadataLocationTest {

    @TempDir
    Path temp;

    private final MediaLibraryRepository libraries = mock(MediaLibraryRepository.class);
    private final MediaLibraryDirectoryRepository directories = mock(MediaLibraryDirectoryRepository.class);
    private final StorageNodeRepository storageNodes = mock(StorageNodeRepository.class);
    private final LibraryStoreFactory storeFactory = mock(LibraryStoreFactory.class);
    private final LibraryPathPolicy pathPolicy = mock(LibraryPathPolicy.class);
    private final MediaLibraryService service = new MediaLibraryService(
            libraries, directories, storageNodes, storeFactory, pathPolicy,
                mock(CollectionGroupRepository.class), mock(LibraryScanJobRepository.class),
                mock(LibraryCacheCoordinator.class));

    @BeforeEach
    void setUp() {
        ReflectionTestUtils.setField(service, "contentRoot", temp.toString());
        when(libraries.save(any())).thenAnswer(invocation -> invocation.getArgument(0));
        when(libraries.findAllByOrderByDisplayOrderAscIdAsc()).thenReturn(List.of());
        when(libraries.existsByNameIgnoreCase(any())).thenReturn(false);
        when(storageNodes.findAll()).thenReturn(List.of(StorageNode.builder()
                .id(UUID.randomUUID()).providerType("LOCAL")
                .isReadonly(false).isMaintaining(false).build()));
    }

    @Test
    void creatingWithoutCacheDirectoryGetsSystemManagedLocation() {
        MediaLibrary library = service.createLibrary("普通库", List.of(), Map.of(), null, null, null, null);

        Path managedRoot = Path.of(library.getLocalMetadataRoot());
        assertThat(library.getMetadataRetention()).isEqualTo("LONG_TERM");
        assertThat(managedRoot).startsWith(temp.resolve("libraries").toAbsolutePath().normalize());
        assertThat(managedRoot.getFileName().toString()).contains("普通库-");
        // 可重建副本改由系统缓存目录承载：库目录下只保留正式区，不再预建 cache/
        assertThat(Files.isDirectory(managedRoot.resolve("formal"))).isTrue();
        assertThat(Files.exists(managedRoot.resolve("cache"))).isFalse();
        // 未指定正式位置：仍走默认 formal/ 区，前端不再需要知道这个目录
        assertThat(library.getFormalMetadataNodeId()).isNull();
        assertThat(library.getFormalMetadataRoot()).isNull();
        // 既有的隔离与跨库互斥校验仍然按实际生效目录执行，不因目录由系统生成而跳过
        verify(pathPolicy).assertFormalCacheIsolated(eq("LONG_TERM"), isNull(), isNull(),
                eq(managedRoot.toString()), any());
        verify(pathPolicy).assertRootsNotClaimedByOtherLibraries(isNull(), eq("LONG_TERM"),
                isNull(), isNull(), eq(managedRoot.toString()));
    }

    @Test
    void legacyExplicitLocalRootAndFormalAreKeptAsGiven() throws Exception {
        Path localRoot = Files.createDirectories(temp.resolve("legacy-local"));
        Path formalRoot = Files.createDirectories(temp.resolve("legacy-formal"));
        UUID formalNode = UUID.randomUUID();
        when(storeFactory.formalStore(any(MediaLibrary.class))).thenReturn(mock(MetadataLocationStore.class));

        MediaLibrary library = service.createLibrary("旧客户端库", List.of(), Map.of(),
                "CACHE_ONLY", formalNode, formalRoot.toString(), localRoot.toString());

        assertThat(library.getMetadataRetention()).isEqualTo("CACHE_ONLY");
        assertThat(library.getLocalMetadataRoot()).isEqualTo(localRoot.toString());
        assertThat(library.getFormalMetadataNodeId()).isEqualTo(formalNode);
        assertThat(library.getFormalMetadataRoot()).isEqualTo(formalRoot.toString());
        // 可重建副本由系统安排，旧客户端显式传入的本地资料根不再被预建 cache/
        assertThat(Files.exists(localRoot.resolve("cache"))).isFalse();
        // 显式正式位置在本地根之外：不得在本地根内再造一份 formal/（不静默改约定）
        assertThat(Files.exists(localRoot.resolve("formal"))).isFalse();
        // 显式正式位置仍做可写性探测（探测对象是刚保存的库行，而非临时候选以外的配置）
        verify(storeFactory).formalStore(any(MediaLibrary.class));
    }

    @Test
    void explicitLegacyPathIsUsedVerbatimWithoutTrimming() throws Exception {
        // 回归：合法路径尾随空格属于路径本身，trim 会静默改变指向。
        Path base = Files.createDirectories(temp.resolve("raw-local"));
        String raw = base + " "; // 以空格结尾的独立目录名
        Files.createDirectories(Path.of(raw));

        MediaLibrary library = service.createLibrary("原值库", List.of(), Map.of(),
                "LONG_TERM", null, null, raw);

        assertThat(library.getLocalMetadataRoot()).isEqualTo(raw);
        assertThat(Files.isDirectory(Path.of(raw, "formal"))).isTrue();
    }

    @Test
    void existingLegacyLibraryKeepsOriginalPathsReadable() {
        String legacyLocal = temp.resolve("old-local-root").toString();
        MediaLibrary legacy = MediaLibrary.builder()
                .id(UUID.randomUUID()).name("历史库")
                .allowedMediaTypes(new ArrayList<>(List.of("BOOK")))
                .settings(new HashMap<>())
                .metadataRetention("LONG_TERM")
                .localMetadataRoot(legacyLocal)
                .displayOrder(0).isDefault(false)
                .build();
        when(directories.findByLibraryId(any())).thenReturn(List.of());

        LibraryView view = service.toLibraryView(legacy);

        // 升级/打开编辑框/保存其他字段都不改写旧目录，读取仍以库行原值为准
        assertThat(view.localMetadataRoot()).isEqualTo(legacyLocal);
        assertThat(view.metadataRetention()).isEqualTo("LONG_TERM");
        assertThat(view.formalMetadataNodeId()).isNull();
        assertThat(view.formalMetadataRoot()).isNull();
    }

    @Test
    void noWritableLocalNodeFailsBeforePersisting() {
        when(storageNodes.findAll()).thenReturn(List.of());

        assertThatThrownBy(() -> service.createLibrary("无节点库", List.of(), Map.of(),
                null, null, null, null))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("本地存储节点");
        verify(libraries, never()).save(any());
    }
}
