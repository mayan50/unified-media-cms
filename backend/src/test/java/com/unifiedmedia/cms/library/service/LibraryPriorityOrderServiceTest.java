package com.unifiedmedia.cms.library.service;

import com.unifiedmedia.cms.entity.MediaLibrary;
import com.unifiedmedia.cms.library.dto.LibraryViews.LibraryView;
import com.unifiedmedia.cms.library.store.LibraryStoreFactory;
import com.unifiedmedia.cms.repository.MediaLibraryDirectoryRepository;
import com.unifiedmedia.cms.repository.MediaLibraryRepository;
import com.unifiedmedia.cms.repository.StorageNodeRepository;
import jakarta.persistence.EntityManager;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.test.util.ReflectionTestUtils;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import com.unifiedmedia.cms.repository.CollectionGroupRepository;
import com.unifiedmedia.cms.repository.LibraryScanJobRepository;
import com.unifiedmedia.cms.library.store.LibraryCacheCoordinator;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 资源库优先级顺序的服务层回归（REQ-LIBRARY-01 2026-11-17 定案）。
 *
 * <p>默认库概念本定案已撤下：不再有 setDefault/clearDefaultFlags 行为，本类只验证
 * 优先级排列的校验、单列写入隔离与遗留 isDefault 字段的只读透传。真实 ORM 的并发隔离由
 * {@link LibraryReorderIsolationRegressionTest} 用 H2 + 真实 Hibernate 覆盖。
 * 纯 Mockito，不启 Spring、不碰数据库与文件系统（除临时本地资料根）。
 */
class LibraryPriorityOrderServiceTest {

    @TempDir
    Path temp;

    private final MediaLibraryRepository libraries = mock(MediaLibraryRepository.class);
    private final MediaLibraryDirectoryRepository directories = mock(MediaLibraryDirectoryRepository.class);
    private final StorageNodeRepository storageNodes = mock(StorageNodeRepository.class);
    private final LibraryStoreFactory storeFactory = mock(LibraryStoreFactory.class);
    private final LibraryPathPolicy pathPolicy = mock(LibraryPathPolicy.class);
    private final EntityManager entityManager = mock(EntityManager.class);
    private final MediaLibraryService service = new MediaLibraryService(
            libraries, directories, storageNodes, storeFactory, pathPolicy,
                mock(CollectionGroupRepository.class), mock(LibraryScanJobRepository.class),
                mock(LibraryCacheCoordinator.class));

    @BeforeEach
    void setUp() {
        ReflectionTestUtils.setField(service, "contentRoot", temp.toString());
        ReflectionTestUtils.setField(service, "entityManager", entityManager);
        when(libraries.save(any())).thenAnswer(invocation -> invocation.getArgument(0));
    }

    private MediaLibrary library(String name, int displayOrder) {
        return MediaLibrary.builder()
                .id(UUID.randomUUID()).name(name)
                .allowedMediaTypes(new ArrayList<>())
                .settings(new java.util.HashMap<>())
                .metadataRetention("LONG_TERM")
                .localMetadataRoot(temp.resolve("root-" + name).toString())
                .displayOrder(displayOrder).isDefault(false)
                .build();
    }

    @Test
    void reorderRejectsEmptyPartialExtraAndDuplicateIdSets() {
        MediaLibrary a = library("甲", 0);
        MediaLibrary b = library("乙", 1);
        MediaLibrary c = library("丙", 2);
        when(libraries.findAllByOrderByDisplayOrderAscIdAsc()).thenReturn(List.of(a, b, c));

        assertThatThrownBy(() -> service.reorder(null)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> service.reorder(List.of())).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> service.reorder(List.of(a.getId(), b.getId())))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> service.reorder(List.of(a.getId(), b.getId(), UUID.randomUUID())))
                .isInstanceOf(IllegalArgumentException.class);
        // 同尺寸但含重复：集合不等价，仍拒绝。
        assertThatThrownBy(() -> service.reorder(List.of(a.getId(), a.getId(), b.getId())))
                .isInstanceOf(IllegalArgumentException.class);
        verify(libraries, never()).updateDisplayOrder(any(), org.mockito.ArgumentMatchers.anyInt());
        verify(libraries, never()).save(any());
    }

    @Test
    void reorderWritesOnlyDisplayOrderColumnAndReturnsFreshRead() {
        MediaLibrary a = library("甲", 0);
        MediaLibrary b = library("乙", 1);
        MediaLibrary c = library("丙", 2);
        // 第一次为校验加载；批量更新并清空上下文后，第二次为控制器返回值的全新读取。
        when(libraries.findAllByOrderByDisplayOrderAscIdAsc())
                .thenReturn(List.of(a, b, c))
                .thenReturn(List.of(c, a, b));

        List<MediaLibrary> result = service.reorder(List.of(c.getId(), a.getId(), b.getId()));

        verify(libraries).updateDisplayOrder(eq(c.getId()), eq(0));
        verify(libraries).updateDisplayOrder(eq(a.getId()), eq(1));
        verify(libraries).updateDisplayOrder(eq(b.getId()), eq(2));
        // P2-2 修复核心：排序绝不整实体 save，库名/设置/类型/遗留 is_default 不可能被本事务回写。
        verify(libraries, never()).save(any());
        verify(entityManager).flush();
        verify(entityManager).clear();
        assertThat(result).extracting(MediaLibrary::getId)
                .containsExactly(c.getId(), a.getId(), b.getId());
    }

    @Test
    void listingAndViewsFollowPersistedOrderAndPassThroughLegacyDefaultFlag() {
        MediaLibrary a = library("甲", 0);
        MediaLibrary b = library("乙", 1);
        // 遗留列在历史数据里可能仍为 true：DTO 只读透传，但不再有任何业务代码会写入它。
        b.setIsDefault(true);
        when(libraries.findAllByOrderByDisplayOrderAscIdAsc()).thenReturn(List.of(a, b));
        when(directories.findByLibraryId(any())).thenReturn(List.of());

        assertThat(service.listLibraries()).extracting(MediaLibrary::getId)
                .containsExactly(a.getId(), b.getId());

        List<LibraryView> views = service.listLibraryViews();
        assertThat(views).hasSize(2);
        assertThat(views.get(0).displayOrder()).isZero();
        assertThat(views.get(0).isDefault()).isFalse();
        assertThat(views.get(1).displayOrder()).isEqualTo(1);
        assertThat(views.get(1).isDefault()).isTrue();
    }

    @Test
    void createdLibraryAppendsAtPersistedTailAndIsNeverDefault() throws Exception {
        MediaLibrary existing1 = library("旧库一", 0);
        MediaLibrary existing2 = library("旧库二", 1);
        when(libraries.findAllByOrderByDisplayOrderAscIdAsc()).thenReturn(List.of(existing1, existing2));
        when(libraries.existsByNameIgnoreCase("新库")).thenReturn(false);
        Path localRoot = temp.resolve("new-root");
        java.nio.file.Files.createDirectories(localRoot);

        MediaLibrary created = service.createLibrary(
                "新库", List.of(), new java.util.HashMap<>(), "LONG_TERM", null, null, localRoot.toString());

        assertThat(created.getDisplayOrder()).isEqualTo(2);
        assertThat(created.getIsDefault()).isFalse();
    }
}
