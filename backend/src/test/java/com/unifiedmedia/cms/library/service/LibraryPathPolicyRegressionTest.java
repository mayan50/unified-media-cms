package com.unifiedmedia.cms.library.service;

import com.unifiedmedia.cms.entity.MediaLibrary;
import com.unifiedmedia.cms.entity.StorageNode;
import com.unifiedmedia.cms.repository.MediaLibraryRepository;
import com.unifiedmedia.cms.repository.StorageNodeRepository;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * 返工 S1 回归：正式资料位置与本地缓存物理隔离。
 * 审查反例：正式/缓存路径允许相同或互相包含，缓存淘汰可删掉唯一正式清单。
 * 本类覆盖：同路径、正式位于缓存内、缓存位于正式内三种重叠全部拒绝；隔离路径放行；
 * 淘汰前防御性复核在配置被外部改坏时 fail-closed。
 * 返工 S1 补（已有相同根引用）：本地资料根跨库互斥、本地/正式位跨库重叠拒绝、
 * 共享显式正式根（设计能力）放行、清理入口对跨库共址 fail-closed。
 */
class LibraryPathPolicyRegressionTest {

    @TempDir
    Path temp;

    private final StorageNodeRepository storageNodes = mock(StorageNodeRepository.class);
    private final MediaLibraryRepository libraries = mock(MediaLibraryRepository.class);
    private final LibraryPathPolicy policy = new LibraryPathPolicy(storageNodes, libraries);

    private void givenExistingLibraries(MediaLibrary... existing) {
        when(libraries.findAll()).thenReturn(List.of(existing));
    }

    private StorageNode localNode(UUID nodeId) {
        StorageNode node = StorageNode.builder().id(nodeId).providerType("LOCAL").build();
        when(storageNodes.findById(nodeId)).thenReturn(Optional.of(node));
        return node;
    }

    @Test
    void identicalFormalAndCacheRootsRejected() throws Exception {
        Path shared = Files.createDirectories(temp.resolve("shared"));
        Files.createDirectories(shared.resolve("cache"));
        UUID nodeId = UUID.randomUUID();
        localNode(nodeId);
        assertThatThrownBy(() -> policy.assertFormalCacheIsolated(
                "CACHE_ONLY", nodeId, shared.toString(), shared.toString()))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("物理隔离");
    }

    @Test
    void formalInsideCacheRejected() throws Exception {
        Path localRoot = Files.createDirectories(temp.resolve("meta"));
        Path formalInside = Files.createDirectories(localRoot.resolve("cache").resolve("formal-copy"));
        UUID nodeId = UUID.randomUUID();
        localNode(nodeId);

        assertThatThrownBy(() -> policy.assertFormalCacheIsolated(
                "CACHE_ONLY", nodeId, formalInside.toString(), localRoot.toString()))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("物理隔离");
    }

    @Test
    void cacheInsideFormalRejected() throws Exception {
        // 显式正式根 formal；把本地根放到 formal 内部，使 localRoot/cache 成为 formal 的子孙。
        Path formalRoot = Files.createDirectories(temp.resolve("formal-x"));
        Path localRoot = Files.createDirectories(formalRoot.resolve("nested-meta"));
        Files.createDirectories(localRoot.resolve("cache"));
        UUID nodeId = UUID.randomUUID();
        localNode(nodeId);

        assertThatThrownBy(() -> policy.assertFormalCacheIsolated(
                "CACHE_ONLY", nodeId, formalRoot.toString(), localRoot.toString()))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("物理隔离");
    }

    @Test
    void isolatedRootsAcceptedAndLongTermDefaultsWork() throws Exception {
        Path localRoot = Files.createDirectories(temp.resolve("meta3"));
        Path formalRoot = Files.createDirectories(temp.resolve("formal3"));
        UUID nodeId = UUID.randomUUID();
        localNode(nodeId);

        assertThatCode(() -> policy.assertFormalCacheIsolated(
                "CACHE_ONLY", nodeId, formalRoot.toString(), localRoot.toString())).doesNotThrowAnyException();
        // 长期库无显式正式节点：正式位默认 localRoot/formal，与 localRoot/cache 天然兄弟隔离。
        assertThatCode(() -> policy.assertFormalCacheIsolated(
                "LONG_TERM", null, null, localRoot.toString())).doesNotThrowAnyException();
    }

    @Test
    void evictionGuardFailsClosedWhenConfigurationTampered() throws Exception {
        Path localRoot = Files.createDirectories(temp.resolve("meta4"));
        Path formalRoot = Files.createDirectories(temp.resolve("formal4"));
        UUID nodeId = UUID.randomUUID();
        localNode(nodeId);

        MediaLibrary healthy = MediaLibrary.builder()
                .metadataRetention("CACHE_ONLY").formalMetadataNodeId(nodeId)
                .formalMetadataRoot(formalRoot.toString()).localMetadataRoot(localRoot.toString()).build();
        Files.createDirectories(localRoot.resolve("cache"));
        assertThatCode(() -> policy.assertCacheEvictionSafe(healthy)).doesNotThrowAnyException();

        // 配置被外部改坏：本地缓存根被改成正式根（cache=formal/cache 落在正式位内），淘汰前复核必须拒绝。
        MediaLibrary tampered = MediaLibrary.builder()
                .metadataRetention("CACHE_ONLY").formalMetadataNodeId(nodeId)
                .formalMetadataRoot(formalRoot.toString()).localMetadataRoot(formalRoot.toString()).build();
        assertThatThrownBy(() -> policy.assertCacheEvictionSafe(tampered))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("物理隔离");
        // fail-closed 的直接证据：正式清单仍在，淘汰没有执行。
        assertThat(Files.exists(formalRoot)).isTrue();
    }

    @Test
    void cacheOnlyWithoutFormalLocationRejected() {
        assertThatThrownBy(() -> policy.assertFormalCacheIsolated(
                "CACHE_ONLY", null, null, temp.resolve("meta5").toString()))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("正式资料位置");
    }

    // ------------------------------------------- S1 补：跨库相同根引用（浏览器共址事故反例）

    private MediaLibrary existingLibrary(String name, String retention, UUID formalNodeId,
                                         String formalRoot, String localRoot) {
        return MediaLibrary.builder()
                .id(UUID.randomUUID()).name(name).metadataRetention(retention)
                .formalMetadataNodeId(formalNodeId).formalMetadataRoot(formalRoot)
                .localMetadataRoot(localRoot).build();
    }

    @Test
    void identicalLocalRootAcrossLibrariesRejected() throws Exception {
        // 浏览器隔离栈真实反例：两次建库复用同一 meta 根，清单相对路径共址后互相覆盖。
        Path sharedMeta = Files.createDirectories(temp.resolve("meta-shared"));
        givenExistingLibraries(existingLibrary("先建库", "LONG_TERM", null, null, sharedMeta.toString()));

        assertThatThrownBy(() -> policy.assertRootsNotClaimedByOtherLibraries(
                null, "LONG_TERM", null, null, sharedMeta.toString()))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("已被其他资源库引用");
    }

    @Test
    void nestedLocalRootAcrossLibrariesRejected() throws Exception {
        Path parentMeta = Files.createDirectories(temp.resolve("meta-parent"));
        Path childMeta = Files.createDirectories(parentMeta.resolve("meta-child"));
        givenExistingLibraries(existingLibrary("父库", "LONG_TERM", null, null, parentMeta.toString()));

        // 新库本地根落在别库本地根内部：缓存淘汰/清单写入都会跨库互相影响。
        assertThatThrownBy(() -> policy.assertRootsNotClaimedByOtherLibraries(
                null, "LONG_TERM", null, null, childMeta.toString()))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("已被其他资源库引用");

        // 反向包含同样拒绝（先建子库、再建父库）。
        givenExistingLibraries(existingLibrary("子库", "LONG_TERM", null, null, childMeta.toString()));
        assertThatThrownBy(() -> policy.assertRootsNotClaimedByOtherLibraries(
                null, "LONG_TERM", null, null, parentMeta.toString()))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("已被其他资源库引用");
    }

    @Test
    void candidateLocalRootOverlappingOtherFormalRootRejected() throws Exception {
        // 别库显式正式根 formal-x；新库把本地根设到它内部，缓存淘汰可能删掉别库正式清单。
        Path otherFormal = Files.createDirectories(temp.resolve("formal-x"));
        Path intrudingMeta = Files.createDirectories(otherFormal.resolve("meta-intruder"));
        UUID formalNodeId = UUID.randomUUID();
        localNode(formalNodeId);
        givenExistingLibraries(existingLibrary("正式位持有库", "CACHE_ONLY",
                formalNodeId, otherFormal.toString(), temp.resolve("other-meta").toString()));

        assertThatThrownBy(() -> policy.assertRootsNotClaimedByOtherLibraries(
                null, "LONG_TERM", null, null, intrudingMeta.toString()))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("其他资源库的正式资料位置重叠");
    }

    @Test
    void candidateFormalRootOverlappingOtherLocalRootRejected() throws Exception {
        // 新库显式正式根落进别库本地工作区：别库淘汰缓存会误删新库唯一正式副本。
        Path otherLocal = Files.createDirectories(temp.resolve("other-local"));
        Path candidateFormal = Files.createDirectories(otherLocal.resolve("formal-nested"));
        UUID candidateNodeId = UUID.randomUUID();
        localNode(candidateNodeId);
        givenExistingLibraries(existingLibrary("本地工作区持有库", "LONG_TERM",
                null, null, otherLocal.toString()));

        assertThatThrownBy(() -> policy.assertRootsNotClaimedByOtherLibraries(
                null, "CACHE_ONLY", candidateNodeId, candidateFormal.toString(),
                temp.resolve("new-local").toString()))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("其他资源库的本地资料根重叠");
    }

    @Test
    void sharedExplicitFormalRootWithDistinctLocalRootsAllowed() throws Exception {
        // 设计能力：多库锚定同一显式正式存储（可携带资料/跨库恢复依赖此布局），
        // 只要本地工作区各自独立，就不得误拒。
        Path sharedFormal = Files.createDirectories(temp.resolve("formal-shared"));
        Path localOne = Files.createDirectories(temp.resolve("meta-one"));
        Path localTwo = Files.createDirectories(temp.resolve("meta-two"));
        UUID formalNodeId = UUID.randomUUID();
        localNode(formalNodeId);
        givenExistingLibraries(existingLibrary("先建库", "CACHE_ONLY",
                formalNodeId, sharedFormal.toString(), localOne.toString()));

        assertThatCode(() -> policy.assertRootsNotClaimedByOtherLibraries(
                null, "CACHE_ONLY", formalNodeId, sharedFormal.toString(), localTwo.toString()))
                .doesNotThrowAnyException();
    }

    @Test
    void evictionFailsClosedWhenAnotherLibraryClaimsSameLocalRoot() throws Exception {
        // 清理入口的跨库复核：外部改坏配置导致两库共用本地根时，淘汰 fail-closed，不删任何文件。
        Path sharedMeta = Files.createDirectories(temp.resolve("meta-tampered"));
        Files.createDirectories(sharedMeta.resolve("cache"));
        UUID selfId = UUID.randomUUID();
        MediaLibrary self = MediaLibrary.builder()
                .id(selfId).name("本库").metadataRetention("LONG_TERM")
                .localMetadataRoot(sharedMeta.toString()).build();
        givenExistingLibraries(
                existingLibrary("外部改配库", "LONG_TERM", null, null, sharedMeta.toString()));

        assertThatThrownBy(() -> policy.assertCacheEvictionSafe(self))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("已被其他资源库引用");
        assertThat(Files.exists(sharedMeta)).isTrue();
    }
}
