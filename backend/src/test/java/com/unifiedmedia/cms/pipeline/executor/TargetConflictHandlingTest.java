package com.unifiedmedia.cms.pipeline.executor;

import com.unifiedmedia.cms.content.ManagedResourceCleanup;
import com.unifiedmedia.cms.entity.*;
import com.unifiedmedia.cms.pipeline.core.*;
import com.unifiedmedia.cms.pipeline.spi.TemporaryFileService;
import com.unifiedmedia.cms.pipeline.storage.*;
import com.unifiedmedia.cms.repository.*;
import com.unifiedmedia.cms.service.VfsUriResolverImpl;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionStatus;
import org.springframework.transaction.support.SimpleTransactionStatus;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.*;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/**
 * 复核同名冲突修复：
 * 1. COPY 路径 ASK/SKIP 穿透 VfsSaveExecutor.executeOne（不再被包装为普通保存失败）；
 * 2. OVERWRITE 先写暂存并核验新文件，失败时绝不删旧目标；
 * 3. 用户确认期间目标文件变化时重新触发 ASK 核对，绝不盲目替换另一份文件；
 * 4. REUSE_EXISTING 仅在内容一致时允许复用，内容不同绝不把新输入指纹写入旧文件；
 * 5. KEEP_BOTH 重试幂等，不重复多出 (3)；
 * 6. MOVE 遵守同名冲突策略（ASK/SKIP/OVERWRITE），失败时完整保留源文件与旧目标。
 */
class TargetConflictHandlingTest {

    @Test
    void copyAskAndSkipPenetrateVfsSaveExecutorWithoutWrapping(@TempDir Path tempDir) throws Exception {
        Path incoming = tempDir.resolve("in.txt");
        Files.writeString(incoming, "incoming-new-body");
        String hash = DigestUtil.computeContentHash(incoming);

        var targetNode = StorageNode.builder().id(UUID.randomUUID()).name("115").providerType("CLOUD_115").build();
        var adapter = mock(StorageAdapter.class);
        when(adapter.canonicalPath(eq(targetNode), anyString())).thenAnswer(i -> i.getArgument(1));
        when(adapter.exists(eq(targetNode), eq("/books/三体/三体.txt"))).thenReturn(true);
        when(adapter.inspectExistingTarget(eq(targetNode), eq("/books/三体/三体.txt"), eq(incoming)))
                .thenReturn(Optional.of(new StorageAdapter.ExistingTargetInfo(999L, Instant.parse("2026-11-20T00:00:00Z"), Boolean.FALSE)));

        var verified = buildVerifiedPublication(targetNode, adapter, incoming);
        var executor = buildExecutor(targetNode, verified, mock(SourceMovePublication.class));

        var cmd = VfsSaveCommand.fromSandbox(incoming.toFile(), MediaCategory.BOOK, AssetRole.ORIGINAL_SOURCE,
                TargetEntityType.ASSET_FILE, "三体.txt")
                .withTargetRelativePath("三体/三体.txt");

        // 1) COPY + ASK：必须原样抛出 TargetConflictPendingException
        var askOwner = new PublicationOwner(UUID.randomUUID(), UUID.randomUUID(), null, null, Set.of())
                .withConflict(TargetConflictPolicy.ASK, null);
        var askBatch = new PublicationBatch(UUID.randomUUID(), askOwner, null, null,
                targetNode.getId().toString(), "/books", (l, m) -> {}, () -> {});
        assertThatThrownBy(() -> executor.executeDeferred(List.of(cmd), askBatch, t -> mock(PublicationRecordWriter.class)))
                .isInstanceOf(TargetConflictPendingException.class)
                .satisfies(ex -> {
                    var snap = ((TargetConflictPendingException) ex).snapshot();
                    assertThat(snap.existingSize()).isEqualTo(999L);
                    assertThat(snap.contentMatches()).isFalse();
                    assertThat(snap.inputHash()).isEqualTo(hash);
                });

        // 2) COPY + SKIP：必须无失败、无落盘、目标与源均不动
        var skipOwner = new PublicationOwner(UUID.randomUUID(), UUID.randomUUID(), null, null, Set.of())
                .withConflict(TargetConflictPolicy.SKIP, null);
        var skipBatch = new PublicationBatch(UUID.randomUUID(), skipOwner, null, null,
                targetNode.getId().toString(), "/books", (l, m) -> {}, () -> {});
        var skipResult = executor.executeDeferred(List.of(cmd), skipBatch, t -> mock(PublicationRecordWriter.class));
        assertThat(skipResult.result().hasFailures()).isFalse();
        assertThat(skipResult.result().savedFiles()).isEmpty();
        verify(adapter, never()).delete(any(), any());
    }

    @Test
    void overwriteWritesAndVerifiesBeforeTouchingOldTargetAndReasksOnTargetChange(@TempDir Path tempDir) throws Exception {
        Path incoming = tempDir.resolve("in.txt");
        Files.writeString(incoming, "new-content-v2");
        String hash = DigestUtil.computeContentHash(incoming);

        var targetNode = StorageNode.builder().id(UUID.randomUUID()).name("115").providerType("CLOUD_115").build();
        var adapter = mock(StorageAdapter.class);
        when(adapter.isLocalZeroCopy()).thenReturn(false);
        when(adapter.canonicalPath(eq(targetNode), anyString())).thenAnswer(i -> i.getArgument(1));
        when(adapter.exists(eq(targetNode), eq("/books/三体.txt"))).thenReturn(true);
        when(adapter.inspectExistingTarget(eq(targetNode), eq("/books/三体.txt"), eq(incoming)))
                .thenReturn(Optional.of(new StorageAdapter.ExistingTargetInfo(500L, Instant.parse("2026-11-20T00:00:00Z"), Boolean.FALSE)));
        // 模拟上传暂存文件阶段失败
        when(adapter.publishWithAttemptToken(eq(targetNode), eq(incoming), contains(".umc-replace-"), anyString(), any()))
                .thenThrow(new IllegalStateException("network dropped"));

        var verified = buildVerifiedPublication(targetNode, adapter, incoming);
        var cmd = VfsSaveCommand.fromSandbox(incoming.toFile(), MediaCategory.BOOK, AssetRole.ORIGINAL_SOURCE,
                TargetEntityType.ASSET_FILE, "三体.txt");

        // 1) 上传失败时绝不能先删旧目标
        var overwriteOwner = new PublicationOwner(UUID.randomUUID(), UUID.randomUUID(), null, null, Set.of())
                .withConflict(TargetConflictPolicy.OVERWRITE, null);
        assertThatThrownBy(() -> verified.publishFile(cmd, targetNode, "/books/三体.txt", overwriteOwner, mock(PublicationRecordWriter.class)))
                .isInstanceOf(PublicationStageException.class);
        verify(adapter, never()).delete(eq(targetNode), eq("/books/三体.txt"));

        // 2) 用户确认后目标体积变化 → 拒绝过期决定并重新抛出 ASK
        var staleSnap = new TargetConflictPendingException.ConflictSnapshot(
                targetNode.getId(), "/books/三体.txt", "/books/三体.txt", "三体.txt",
                hash, Files.size(incoming), null, 123L, "2026-11-19T00:00:00Z", Boolean.FALSE, "OVERWRITE");
        var changedOwner = new PublicationOwner(UUID.randomUUID(), UUID.randomUUID(), null, null, Set.of())
                .withConflict(TargetConflictPolicy.ASK, TargetConflictChoice.OVERWRITE, staleSnap);
        assertThatThrownBy(() -> verified.publishFile(cmd, targetNode, "/books/三体.txt", changedOwner, mock(PublicationRecordWriter.class)))
                .isInstanceOf(TargetConflictPendingException.class)
                .satisfies(ex -> assertThat(((TargetConflictPendingException) ex).snapshot().existingSize()).isEqualTo(500L));

        // 3) 即使大小与修改时间完全一致，只要对象 ID（canonicalDestination）变化也必须重新询问
        when(adapter.inspectExistingTarget(eq(targetNode), eq("/books/三体.txt"), eq(incoming)))
                .thenReturn(Optional.of(new StorageAdapter.ExistingTargetInfo(500L, Instant.parse("2026-11-20T00:00:00Z"), Boolean.FALSE, "/20/9999")));
        var sameSizeDifferentIdSnap = new TargetConflictPendingException.ConflictSnapshot(
                targetNode.getId(), "/books/三体.txt", "/20/1001", "三体.txt",
                hash, Files.size(incoming), null, 500L, "2026-11-20T00:00:00Z", Boolean.FALSE, "OVERWRITE");
        var swappedIdOwner = new PublicationOwner(UUID.randomUUID(), UUID.randomUUID(), null, null, Set.of())
                .withConflict(TargetConflictPolicy.ASK, TargetConflictChoice.OVERWRITE, sameSizeDifferentIdSnap);
        assertThatThrownBy(() -> verified.publishFile(cmd, targetNode, "/books/三体.txt", swappedIdOwner, mock(PublicationRecordWriter.class)))
                .isInstanceOf(TargetConflictPendingException.class)
                .satisfies(ex -> assertThat(((TargetConflictPendingException) ex).snapshot().canonicalDestination()).isEqualTo("/20/9999"));
    }

    @Test
    void reuseExistingRejectsDifferentContentAndNeverStampsNewInputHash(@TempDir Path tempDir) throws Exception {
        Path incoming = tempDir.resolve("in.txt");
        Files.writeString(incoming, "incoming-content");
        Path differentExisting = tempDir.resolve("existing-diff.txt");
        Files.writeString(differentExisting, "existing-different-content");

        var targetNode = StorageNode.builder().id(UUID.randomUUID()).name("local").providerType("LOCAL").build();
        var adapter = mock(StorageAdapter.class);
        when(adapter.canonicalPath(eq(targetNode), anyString())).thenAnswer(i -> i.getArgument(1));
        when(adapter.exists(eq(targetNode), eq("/books/三体.txt"))).thenReturn(true);
        when(adapter.inspectExistingTarget(eq(targetNode), eq("/books/三体.txt"), eq(incoming)))
                .thenReturn(Optional.of(new StorageAdapter.ExistingTargetInfo(Files.size(differentExisting), Instant.now(), Boolean.FALSE)));
        when(adapter.verifyContent(eq(targetNode), eq("/books/三体.txt"), eq(incoming))).thenReturn(Optional.of(Boolean.FALSE));

        var verified = buildVerifiedPublication(targetNode, adapter, incoming);
        var writer = mock(PublicationRecordWriter.class);
        var cmd = VfsSaveCommand.fromSandbox(incoming.toFile(), MediaCategory.BOOK, AssetRole.ORIGINAL_SOURCE,
                TargetEntityType.ASSET_FILE, "三体.txt");
        var reuseOwner = new PublicationOwner(UUID.randomUUID(), UUID.randomUUID(), null, null, Set.of())
                .withConflict(TargetConflictPolicy.ASK, TargetConflictChoice.REUSE_EXISTING);

        assertThatThrownBy(() -> verified.publishFile(cmd, targetNode, "/books/三体.txt", reuseOwner, writer))
                .isInstanceOf(PublicationStageException.class)
                .hasMessageContaining("内容与本次输入不一致");
        verify(writer, never()).savePublication(any(), any(), any());
    }

    @Test
    void moveRespectsAskSkipAndPreservesSourceOnFailure(@TempDir Path tempDir) throws Exception {
        Path sourceFile = tempDir.resolve("src.txt");
        Files.writeString(sourceFile, "move-source-content");
        Path existingTarget = tempDir.resolve("dst.txt");
        Files.writeString(existingTarget, "existing-target-content");

        UUID srcNodeId = UUID.randomUUID(), dstNodeId = UUID.randomUUID();
        var srcNode = StorageNode.builder().id(srcNodeId).name("src").providerType("LOCAL").build();
        var dstNode = StorageNode.builder().id(dstNodeId).name("dst").providerType("CLOUD_115").build();

        var srcAdapter = mock(StorageAdapter.class);
        var dstAdapter = mock(StorageAdapter.class);
        var vfsSource = VfsFile.builder().storageNodeId(srcNodeId).providerType("LOCAL")
                .remotePath(sourceFile.toString()).fileName("三体.txt").format(MediaFormat.TXT).build();
        when(srcAdapter.downloadToSandbox(eq(srcNode), eq(vfsSource), anyString())).thenReturn(sourceFile);
        when(dstAdapter.canonicalPath(eq(dstNode), anyString())).thenAnswer(i -> i.getArgument(1));
        when(dstAdapter.exists(eq(dstNode), eq("/books/三体.txt"))).thenReturn(true);
        when(dstAdapter.inspectExistingTarget(eq(dstNode), eq("/books/三体.txt"), eq(sourceFile)))
                .thenReturn(Optional.of(new StorageAdapter.ExistingTargetInfo(Files.size(existingTarget), Instant.now(), Boolean.FALSE)));
        when(dstAdapter.isLocalZeroCopy()).thenReturn(false);
        when(dstAdapter.publishWithAttemptToken(eq(dstNode), eq(sourceFile), contains(".umc-replace-"), anyString(), any()))
                .thenThrow(new IllegalStateException("upload failed"));

        var resolver = mock(VfsUriResolverImpl.class);
        when(resolver.resolve(anyString())).thenReturn(vfsSource);
        var nodes = mock(StorageNodeRepository.class);
        when(nodes.findById(srcNodeId)).thenReturn(Optional.of(srcNode));
        var adapters = mock(StorageAdapterRegistry.class);
        when(adapters.getAdapter("LOCAL")).thenReturn(srcAdapter);
        when(adapters.getAdapter("CLOUD_115")).thenReturn(dstAdapter);
        when(adapters.sameResource(any(), any(), any(), any())).thenReturn(false);

        var tx = new FakeTxManager();
        var jdbc = mock(JdbcTemplate.class);
        when(jdbc.queryForObject(anyString(), eq(Long.class), any())).thenReturn(0L);
        var trash = mock(TrashFileRepository.class);
        when(trash.saveAndFlush(any())).thenAnswer(i -> {
            TrashFile tf = i.getArgument(0);
            tf.setId(UUID.randomUUID());
            return tf;
        });

        var movePub = new SourceMovePublication(resolver, nodes, adapters, mock(TemporaryFileService.class),
                trash, mock(AssetRepository.class), mock(AssetFileRepository.class),
                mock(ManagedResourceCleanup.class), tx, jdbc, fakeLock());

        var cmd = VfsSaveCommand.fromUri("local://" + srcNodeId + "/" + sourceFile, MediaCategory.BOOK,
                AssetRole.ORIGINAL_SOURCE, TargetEntityType.ASSET_FILE, "三体.txt", SourceFileAction.MOVE);

        // 1) MOVE + ASK：不再绕开策略，正常抛 TargetConflictPendingException，来源保留
        var askOwner = new PublicationOwner(UUID.randomUUID(), UUID.randomUUID(), null, null, Set.of())
                .withConflict(TargetConflictPolicy.ASK, null);
        assertThatThrownBy(() -> movePub.publishFileDeferredResult(cmd, dstNode, "/books/三体.txt", askOwner, mock(PublicationRecordWriter.class)))
                .isInstanceOf(TargetConflictPendingException.class);
        assertThat(Files.exists(sourceFile)).isTrue();

        // 2) MOVE + SKIP：抛 TargetConflictSkippedException，来源与目标均保留
        var skipOwner = new PublicationOwner(UUID.randomUUID(), UUID.randomUUID(), null, null, Set.of())
                .withConflict(TargetConflictPolicy.SKIP, null);
        assertThatThrownBy(() -> movePub.publishFileDeferredResult(cmd, dstNode, "/books/三体.txt", skipOwner, mock(PublicationRecordWriter.class)))
                .isInstanceOf(TargetConflictSkippedException.class);
        assertThat(Files.exists(sourceFile)).isTrue();

        // 3) MOVE + OVERWRITE 失败：旧目标未被删，来源也保留
        var owOwner = new PublicationOwner(UUID.randomUUID(), UUID.randomUUID(), null, null, Set.of())
                .withConflict(TargetConflictPolicy.OVERWRITE, null);
        assertThatThrownBy(() -> movePub.publishFileDeferredResult(cmd, dstNode, "/books/三体.txt", owOwner, mock(PublicationRecordWriter.class)))
                .isInstanceOf(IllegalStateException.class);
        verify(dstAdapter, never()).delete(eq(dstNode), eq("/books/三体.txt"));
        assertThat(Files.exists(sourceFile)).isTrue();
    }

    @Test
    void newerPolicyUsesRealSourceModifiedTimeNotSandboxTempTime(@TempDir Path tempDir) throws Exception {
        // 沙箱临时副本是「刚刚」创建的（mtime = now），但来源文件真实修改时间早于目标文件
        Path sandboxCopy = tempDir.resolve("sandbox-copy.txt");
        Files.writeString(sandboxCopy, "incoming-older-source-body");

        var targetNode = StorageNode.builder().id(UUID.randomUUID()).name("115").providerType("CLOUD_115").build();
        var adapter = mock(StorageAdapter.class);
        when(adapter.canonicalPath(eq(targetNode), anyString())).thenAnswer(i -> i.getArgument(1));
        when(adapter.exists(eq(targetNode), eq("/books/三体.txt"))).thenReturn(true);
        Instant targetMod = Instant.parse("2026-11-25T12:00:00Z");
        when(adapter.inspectExistingTarget(eq(targetNode), eq("/books/三体.txt"), eq(sandboxCopy)))
                .thenReturn(Optional.of(new StorageAdapter.ExistingTargetInfo(888L, targetMod, Boolean.FALSE, "/20/1001")));

        var verified = buildVerifiedPublication(targetNode, adapter, sandboxCopy);
        var cmd = VfsSaveCommand.fromSandbox(sandboxCopy.toFile(), MediaCategory.BOOK, AssetRole.ORIGINAL_SOURCE,
                TargetEntityType.ASSET_FILE, "三体.txt");

        // 1) 来源真实修改时间早于目标 → 必须 SKIP（绝不误用沙箱副本的「当前时间」去覆盖！）
        var olderSourceOwner = new PublicationOwner(UUID.randomUUID(), UUID.randomUUID(), null, null, Set.of())
                .withConflict(TargetConflictPolicy.NEWER, null)
                .withSourceModifiedAt(Instant.parse("2026-11-20T08:00:00Z"));
        assertThatThrownBy(() -> verified.publishFile(cmd, targetNode, "/books/三体.txt", olderSourceOwner, mock(PublicationRecordWriter.class)))
                .isInstanceOf(TargetConflictSkippedException.class);
        verify(adapter, never()).delete(any(), any());

        // 2) 来源真实修改时间拿不到（null）→ 必须回退 ASK，且快照里不伪造沙箱临时时间
        var unknownSourceModOwner = new PublicationOwner(UUID.randomUUID(), UUID.randomUUID(), null, null, Set.of())
                .withConflict(TargetConflictPolicy.NEWER, null);
        assertThatThrownBy(() -> verified.publishFile(cmd, targetNode, "/books/三体.txt", unknownSourceModOwner, mock(PublicationRecordWriter.class)))
                .isInstanceOf(TargetConflictPendingException.class)
                .satisfies(ex -> assertThat(((TargetConflictPendingException) ex).snapshot().incomingModifiedAt()).isNull());
    }

    @Test
    void latestDoesNotOverwriteStrangerSharedOrModifiedTarget(@TempDir Path tempDir) throws Exception {
        Path incoming = tempDir.resolve("in-latest.txt");
        Files.writeString(incoming, "latest-new-body-v2");
        String hash = DigestUtil.computeContentHash(incoming);

        var targetNode = StorageNode.builder().id(UUID.randomUUID()).name("115").providerType("CLOUD_115").build();
        var adapter = mock(StorageAdapter.class);
        when(adapter.isLocalZeroCopy()).thenReturn(false);
        when(adapter.canonicalPath(eq(targetNode), anyString())).thenAnswer(i -> i.getArgument(1));
        when(adapter.exists(eq(targetNode), eq("/books/三体.txt"))).thenReturn(true);
        when(adapter.inspectExistingTarget(eq(targetNode), eq("/books/三体.txt"), eq(incoming)))
                .thenReturn(Optional.of(new StorageAdapter.ExistingTargetInfo(777L, Instant.parse("2026-11-20T00:00:00Z"), Boolean.FALSE, "/20/9001")));

        var adapters = mock(StorageAdapterRegistry.class);
        when(adapters.getAdapter(targetNode.getProviderType())).thenReturn(adapter);
        var trash = mock(TrashFileRepository.class);
        var jdbc = mock(JdbcTemplate.class);
        when(jdbc.queryForObject(anyString(), eq(Long.class), any())).thenReturn(0L);
        var verified = new VerifiedFilePublication(
                mock(VfsUriResolverImpl.class),
                mock(StorageNodeRepository.class),
                adapters,
                mock(TemporaryFileService.class),
                mock(com.unifiedmedia.cms.pipeline.fetch.RemoteArtifactDownloader.class),
                trash,
                mock(AssetRepository.class),
                mock(AssetFileRepository.class),
                mock(AssetAttachmentRepository.class),
                new FakeTxManager(),
                jdbc,
                fakeLock(),
                mock(com.unifiedmedia.cms.content.BookVersionAttachmentService.class),
                mock(com.unifiedmedia.cms.content.BookCoverReuse.class));
        var cmd = VfsSaveCommand.fromSandbox(incoming.toFile(), MediaCategory.BOOK, AssetRole.ORIGINAL_SOURCE,
                TargetEntityType.ASSET_FILE, "三体.txt");
        UUID myAssetId = UUID.randomUUID();
        var latestOwner = new PublicationOwner(myAssetId, UUID.randomUUID(), null, null, Set.of())
                .withConflict(TargetConflictPolicy.LATEST, null);

        // 1) 陌生/未登记同名文件（数据库零引用）→ LATEST 必须转 ASK，不得盲目覆盖
        when(jdbc.queryForList(contains("FROM asset_files WHERE storage_node_id=?"), any(Object[].class))).thenReturn(List.of());
        assertThatThrownBy(() -> verified.publishFile(cmd, targetNode, "/books/三体.txt", latestOwner, mock(PublicationRecordWriter.class)))
                .isInstanceOf(TargetConflictPendingException.class)
                .satisfies(ex -> {
                    var snap = ((TargetConflictPendingException) ex).snapshot();
                    assertThat(snap.canonicalDestination()).isEqualTo("/20/9001");
                    assertThat(snap.existingSize()).isEqualTo(777L);
                    assertThat(snap.inputHash()).isEqualTo(hash);
                });
        verify(adapter, never()).delete(any(), any());
        verify(adapter, never()).publishWithAttemptToken(any(), any(), any(), any(), any());

        // 2) 归属本作品但实时体积与库内登记不一致（库外被改动）→ LATEST 必须退回 ASK，不得覆盖
        UUID ownedRowId = UUID.randomUUID();
        Map<String, Object> modifiedOwnedRow = new LinkedHashMap<>();
        modifiedOwnedRow.put("id", ownedRowId);
        modifiedOwnedRow.put("asset_id", myAssetId);
        modifiedOwnedRow.put("content_hash", "old-hash-111");
        modifiedOwnedRow.put("file_size", 123L); // 与实时 777L 不一致
        modifiedOwnedRow.put("publication_state", "VALID");
        modifiedOwnedRow.put("asset_role", "ORIGINAL_SOURCE");
        modifiedOwnedRow.put("reading_source", null);
        when(jdbc.queryForList(contains("FROM asset_files WHERE storage_node_id=?"), any(Object[].class)))
                .thenReturn(List.of(modifiedOwnedRow));
        assertThatThrownBy(() -> verified.publishFile(cmd, targetNode, "/books/三体.txt", latestOwner, mock(PublicationRecordWriter.class)))
                .isInstanceOf(TargetConflictPendingException.class);
        verify(adapter, never()).delete(any(), any());

        // 3) 归属另一作品（跨作品共享/占用）→ 触发归属保护 ExistingTargetProtectedException，绝不覆盖
        Map<String, Object> otherWorkRow = new LinkedHashMap<>();
        otherWorkRow.put("id", UUID.randomUUID());
        otherWorkRow.put("asset_id", UUID.randomUUID()); // 不同 assetId
        otherWorkRow.put("content_hash", "other-hash-222");
        otherWorkRow.put("file_size", 777L);
        otherWorkRow.put("publication_state", "VALID");
        otherWorkRow.put("asset_role", "ORIGINAL_SOURCE");
        otherWorkRow.put("reading_source", null);
        when(jdbc.queryForList(contains("FROM asset_files WHERE storage_node_id=?"), any(Object[].class)))
                .thenReturn(List.of(otherWorkRow));
        when(adapter.verifyContent(eq(targetNode), eq("/20/9001"), eq(incoming))).thenReturn(Optional.of(Boolean.FALSE));
        when(adapter.downloadToSandbox(eq(targetNode), any(), anyString())).thenAnswer(inv -> {
            Path tmp = tempDir.resolve("downloaded-" + UUID.randomUUID() + ".txt");
            Files.writeString(tmp, "other-work-content");
            return tmp;
        });
        assertThatThrownBy(() -> verified.publishFile(cmd, targetNode, "/books/三体.txt", latestOwner, mock(PublicationRecordWriter.class)))
                .isInstanceOf(VerifiedFilePublication.ExistingTargetProtectedException.class);
        verify(adapter, never()).delete(any(), any());
    }

    private static VerifiedFilePublication buildVerifiedPublication(StorageNode targetNode, StorageAdapter adapter, Path incoming) {
        var adapters = mock(StorageAdapterRegistry.class);
        when(adapters.getAdapter(targetNode.getProviderType())).thenReturn(adapter);
        var trash = mock(TrashFileRepository.class);
        when(trash.saveAndFlush(any())).thenAnswer(i -> {
            TrashFile tf = i.getArgument(0);
            tf.setId(UUID.randomUUID());
            return tf;
        });
        var jdbc = mock(JdbcTemplate.class);
        when(jdbc.queryForObject(anyString(), eq(Long.class), any())).thenReturn(0L);
        return new VerifiedFilePublication(
                mock(VfsUriResolverImpl.class),
                mock(StorageNodeRepository.class),
                adapters,
                mock(TemporaryFileService.class),
                mock(com.unifiedmedia.cms.pipeline.fetch.RemoteArtifactDownloader.class),
                trash,
                mock(AssetRepository.class),
                mock(AssetFileRepository.class),
                mock(AssetAttachmentRepository.class),
                new FakeTxManager(),
                jdbc,
                fakeLock(),
                mock(com.unifiedmedia.cms.content.BookVersionAttachmentService.class),
                mock(com.unifiedmedia.cms.content.BookCoverReuse.class));
    }

    private static PublicationTargetLock fakeLock() {
        var lock = mock(PublicationTargetLock.class);
        doAnswer(inv -> { ((Runnable) inv.getArgument(2)).run(); return null; })
                .when(lock).run(any(), anyString(), any(Runnable.class));
        return lock;
    }

    private static VfsSaveExecutor buildExecutor(StorageNode targetNode, VerifiedFilePublication verified, SourceMovePublication move) {
        var routing = mock(com.unifiedmedia.cms.service.StorageRoutingService.class);
        when(routing.resolvePreferredNode(eq(targetNode.getId()), anyString(), anyLong()))
                .thenAnswer(inv -> new com.unifiedmedia.cms.service.StorageRoutingService.RoutingResult(
                        targetNode, inv.getArgument(1), inv.getArgument(1)));
        return new VfsSaveExecutor(List.of(), routing, move, verified);
    }

    private static class FakeTxManager implements PlatformTransactionManager {
        @Override public TransactionStatus getTransaction(org.springframework.transaction.TransactionDefinition def) { return new SimpleTransactionStatus(); }
        @Override public void commit(TransactionStatus status) {}
        @Override public void rollback(TransactionStatus status) {}
    }
}
