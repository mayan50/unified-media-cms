package com.unifiedmedia.cms.library.service;

import com.unifiedmedia.cms.entity.MediaLibrary;
import com.unifiedmedia.cms.entity.MediaLibraryDirectory;
import com.unifiedmedia.cms.library.dto.LibraryViews.LibraryView;
import com.unifiedmedia.cms.library.store.LibraryStoreFactory;
import com.unifiedmedia.cms.repository.CollectionGroupRepository;
import com.unifiedmedia.cms.repository.LibraryScanJobRepository;
import com.unifiedmedia.cms.repository.MediaLibraryDirectoryRepository;
import com.unifiedmedia.cms.repository.MediaLibraryRepository;
import com.unifiedmedia.cms.repository.StorageNodeRepository;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.test.util.ReflectionTestUtils;

import java.nio.file.Path;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * 内容目录可读名存库（2026-11-21 定案）回归：云端 canonical 路径是数字 ID，
 * 可读面包屑名链随配置落库（media_library_directories.display_name）、LibraryView 直出，
 * 整理面板首屏不再先闪数字后换地址。历史行 display_name 存的是库名（非路径形态）——
 * 回 null 让前端现场解析回填，不让库名冒充路径；回填入口只认路径形态并校验目录归属。
 */
class LibraryContentDisplayPathTest {

    @TempDir
    Path temp;

    private final MediaLibraryRepository libraries = mock(MediaLibraryRepository.class);
    private final MediaLibraryDirectoryRepository directories = mock(MediaLibraryDirectoryRepository.class);
    private final MediaLibraryService service = new MediaLibraryService(
            libraries, directories, mock(StorageNodeRepository.class), mock(LibraryStoreFactory.class),
            mock(LibraryPathPolicy.class), mock(CollectionGroupRepository.class), mock(LibraryScanJobRepository.class),
            mock(com.unifiedmedia.cms.library.store.LibraryCacheCoordinator.class));

    @org.junit.jupiter.api.BeforeEach
    void setUp() { ReflectionTestUtils.setField(service, "contentRoot", temp.toString()); }

    private static MediaLibrary library() {
        return MediaLibrary.builder().id(UUID.randomUUID()).name("云端书库").build();
    }

    @Test void viewCarriesPathShapedDisplayNameAndRejectsLegacyLibraryNames() {
        var lib = library();
        UUID dirId = UUID.randomUUID();
        var pathStored = MediaLibraryDirectory.builder().id(dirId).libraryId(lib.getId())
                .storageNodeId(UUID.randomUUID()).rootPath("/3541069542321030618/3565185804659590913")
                .role("MEDIA_FORMAL").displayName("/我的网盘/小说").build();
        var legacyNamed = MediaLibraryDirectory.builder().id(UUID.randomUUID()).libraryId(lib.getId())
                .storageNodeId(UUID.randomUUID()).rootPath("/out").role("MEDIA_FORMAL")
                .displayName("云端书库").build();
        // MEDIA_FORMAL 定位命中第一个登记目录：路径形态直出，历史库名形态回 null（不冒充路径）。
        when(directories.findByLibraryId(lib.getId())).thenReturn(java.util.List.of(pathStored, legacyNamed));
        LibraryView view = service.toLibraryView(lib);
        assertThat(view.contentDisplayPath()).isEqualTo("/我的网盘/小说");

        when(directories.findByLibraryId(lib.getId())).thenReturn(java.util.List.of(legacyNamed));
        assertThat(service.toLibraryView(lib).contentDisplayPath()).isNull();
    }

    @Test void backfillPersistsTrimmedPathAndRejectsForeignOrMalformedInput() {
        var lib = library();
        UUID dirId = UUID.randomUUID();
        var directory = MediaLibraryDirectory.builder().id(dirId).libraryId(lib.getId())
                .storageNodeId(UUID.randomUUID()).rootPath("/115").role("MEDIA_FORMAL").displayName("/115").build();
        when(libraries.findById(lib.getId())).thenReturn(Optional.of(lib));
        when(directories.findById(dirId)).thenReturn(Optional.of(directory));
        when(directories.save(any(MediaLibraryDirectory.class))).thenAnswer(inv -> inv.getArgument(0));

        service.updateDirectoryDisplayName(lib.getId(), dirId, " /我的网盘/小说 ");
        assertThat(directory.getDisplayName()).isEqualTo("/我的网盘/小说");

        // 跨库目录、非路径形态、不存在目录：如实拒绝，不落库。
        var foreign = MediaLibraryDirectory.builder().id(UUID.randomUUID()).libraryId(UUID.randomUUID())
                .storageNodeId(UUID.randomUUID()).rootPath("/x").role("MEDIA_FORMAL").displayName("/x").build();
        when(directories.findById(foreign.getId())).thenReturn(Optional.of(foreign));
        assertThatThrownBy(() -> service.updateDirectoryDisplayName(lib.getId(), foreign.getId(), "/p"))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("不属于");
        assertThatThrownBy(() -> service.updateDirectoryDisplayName(lib.getId(), dirId, "云端书库"))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("路径形态");
        assertThatThrownBy(() -> service.updateDirectoryDisplayName(lib.getId(), UUID.randomUUID(), "/p"))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("目录不存在");
    }
}
