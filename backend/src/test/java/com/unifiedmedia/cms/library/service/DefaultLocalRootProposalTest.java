package com.unifiedmedia.cms.library.service;

import com.unifiedmedia.cms.entity.StorageNode;
import com.unifiedmedia.cms.library.dto.LibraryViews.DefaultLocalRootView;
import com.unifiedmedia.cms.library.store.LibraryStoreFactory;
import com.unifiedmedia.cms.repository.MediaLibraryDirectoryRepository;
import com.unifiedmedia.cms.repository.MediaLibraryRepository;
import com.unifiedmedia.cms.repository.StorageNodeRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.test.util.ReflectionTestUtils;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.UUID;

import com.unifiedmedia.cms.repository.CollectionGroupRepository;
import com.unifiedmedia.cms.repository.LibraryScanJobRepository;
import com.unifiedmedia.cms.library.store.LibraryCacheCoordinator;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * U4 回归：新建库本地资料根的服务器侧默认建议。
 * 审查反例：本地目录每次必选空字段，把系统可承担的默认工作退回逐库手选。
 * 口径：建议必须位于部署受控基目录下、每库唯一、保留名称可读段（含中文）、
 * 纯只读无磁盘副作用；只读/维护中节点不得入选，全部不可写时显式报错。
 */
class DefaultLocalRootProposalTest {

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
    }

    private StorageNode node(String provider, Boolean readonly, Boolean maintaining) {
        return StorageNode.builder()
                .id(UUID.randomUUID()).providerType(provider)
                .isReadonly(readonly).isMaintaining(maintaining)
                .build();
    }

    @Test
    void proposalIsUniqueUnderControlledBaseAndCreatesNothing() {
        StorageNode local = node("LOCAL", false, false);
        when(storageNodes.findAll()).thenReturn(List.of(local));

        DefaultLocalRootView first = service.proposeDefaultLocalRoot("浏览器验收库 A");
        DefaultLocalRootView second = service.proposeDefaultLocalRoot("浏览器验收库 A");

        assertThat(first.storageNodeId()).isEqualTo(local.getId());
        assertThat(first.baseRoot()).isEqualTo(temp.resolve("libraries").toAbsolutePath().normalize().toString());
        assertThat(first.path()).startsWith(first.baseRoot() + java.io.File.separator);
        // 可读名称段保留（含中文），后接唯一短码，两次建议绝不相同
        assertThat(first.path()).contains("浏览器验收库-A-");
        assertThat(first.path()).isNotEqualTo(second.path());
        // 纯建议：不预建目录，创建职责仍在创建接口的既有事务内
        assertThat(Files.exists(Path.of(first.path()))).isFalse();
        assertThat(Files.exists(Path.of(second.path()))).isFalse();
    }

    @Test
    void readonlyAndMaintainingNodesAreSkipped() {
        StorageNode writable = node("LOCAL", false, false);
        when(storageNodes.findAll()).thenReturn(List.of(
                node("LOCAL", true, false), node("LOCAL", false, true), writable));

        DefaultLocalRootView proposal = service.proposeDefaultLocalRoot(null);

        assertThat(proposal.storageNodeId()).isEqualTo(writable.getId());
        // 无名/空白名回落稳定前缀
        assertThat(proposal.path()).contains("library-");
    }

    @Test
    void noWritableLocalNodeFailsExplicitly() {
        when(storageNodes.findAll()).thenReturn(List.of(
                node("LOCAL", true, false), node("WEBDAV", false, false)));

        assertThatThrownBy(() -> service.proposeDefaultLocalRoot("x"))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("本地存储节点");
    }
}
