package com.unifiedmedia.cms.product;

import com.github.sardine.DavResource;
import com.github.sardine.Sardine;
import com.unifiedmedia.cms.content.BookContentService;
import com.unifiedmedia.cms.entity.AssetFile;
import com.unifiedmedia.cms.entity.StorageNode;
import com.unifiedmedia.cms.pipeline.core.*;
import com.unifiedmedia.cms.pipeline.spi.FileContentCache;
import com.unifiedmedia.cms.pipeline.spi.TemporaryFileService;
import com.unifiedmedia.cms.pipeline.storage.StorageAdapterRegistry;
import com.unifiedmedia.cms.pipeline.storage.WebDAVStorageAdapter;
import com.unifiedmedia.cms.pipeline.storage.WebDavClientFactory;
import com.unifiedmedia.cms.repository.AssetFileRepository;
import com.unifiedmedia.cms.repository.StorageNodeRepository;
import com.unifiedmedia.cms.security.resolve.SecretConfigValueResolver;
import com.unifiedmedia.cms.security.storage.StorageCredentialPolicy;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.TransactionStatus;
import org.springframework.transaction.support.SimpleTransactionStatus;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/**
 * A01 远端按路径旧原件清理隔离回归：
 * 1. WebDAV 复用强 ETag 的 sourceRevision + If-Match deleteSource：
 *    - 回读后、二次版本复核前目标被换成另一份同大小文件 → 拒绝删除（零 DELETE），保留远端新文件与 DB 登记；
 *    - 二次版本复核后、DELETE If-Match 到达前目标被换成另一份文件 → 服务端按 If-Match 拒绝（412），保留远端新文件与 DB 登记；
 *    - 服务端未提供强 ETag → 拒绝删除，保留文件与登记；
 *    - 目标未变化 → 带正确 If-Match 删除成功并清理 DB 登记与库关联；
 * 2. 无稳定对象标识且不支持条件删除的远端（如 S3 普通路径删除）：
 *    - 绝不退回无条件 delete，保留远端文件与 DB 登记并记录具体原因；
 *    - 仅当明确确认不存在（exists=false）时才允许清理旧登记；连接异常时保留登记。
 */
class RemoteOldOriginalCleanupTest {

    @Test
    void webdavSwapAfterReadbackBeforeDeletePreservesNewFileAndRegistration(@TempDir Path tempDir) throws Exception {
        UUID assetId = UUID.randomUUID();
        UUID nodeId = UUID.randomUUID();
        UUID oldFileId = UUID.randomUUID();
        String remotePath = "/books/three-body/book.txt";
        String expectedUrl = "https://dav.example.test/dav/books/three-body/book.txt";

        byte[] origBytes = "原版旧原件内容-AAA111".getBytes(StandardCharsets.UTF_8);
        byte[] swappedSameSizeBytes = "替换新文件内容-BBB222".getBytes(StandardCharsets.UTF_8);
        assertThat(swappedSameSizeBytes.length).isEqualTo(origBytes.length);
        String origHash = DigestUtil.computeBytesHash(origBytes);

        // 受控内存 WebDAV 服务端状态（严格校验 If-Match 强 ETag）
        AtomicReference<byte[]> liveBytes = new AtomicReference<>(origBytes);
        AtomicReference<String> liveEtag = new AtomicReference<>("\"etag-v1\"");
        AtomicBoolean liveExists = new AtomicBoolean(true);
        AtomicInteger deleteRequests = new AtomicInteger(0);
        AtomicReference<String> lastIfMatchHeader = new AtomicReference<>();
        AtomicReference<Runnable> afterGetHook = new AtomicReference<>();
        AtomicReference<Runnable> beforeDeleteHook = new AtomicReference<>();

        Sardine sardine = mock(Sardine.class);
        when(sardine.exists(expectedUrl)).thenAnswer(inv -> liveExists.get());
        when(sardine.list(eq(expectedUrl), eq(0))).thenAnswer(inv -> {
            if (!liveExists.get()) throw new IOException("404 Not Found");
            DavResource res = mock(DavResource.class);
            when(res.isDirectory()).thenReturn(false);
            when(res.getEtag()).thenReturn(liveEtag.get());
            when(res.getContentLength()).thenReturn((long) liveBytes.get().length);
            return List.of(res);
        });
        when(sardine.get(eq(expectedUrl), anyMap())).thenAnswer(inv -> {
            Map<String, String> headers = inv.getArgument(1);
            String ifMatch = headers.get("If-Match");
            if (ifMatch != null && !ifMatch.equals(liveEtag.get())) {
                throw new IOException("412 Precondition Failed");
            }
            byte[] payload = liveBytes.get();
            Runnable hook = afterGetHook.getAndSet(null);
            if (hook != null) hook.run();
            return new ByteArrayInputStream(payload);
        });
        when(sardine.get(eq(expectedUrl))).thenAnswer(inv -> {
            byte[] payload = liveBytes.get();
            Runnable hook = afterGetHook.getAndSet(null);
            if (hook != null) hook.run();
            return new ByteArrayInputStream(payload);
        });
        doAnswer(inv -> {
            deleteRequests.incrementAndGet();
            Map<String, String> headers = inv.getArgument(1);
            String ifMatch = headers.get("If-Match");
            lastIfMatchHeader.set(ifMatch);
            Runnable hook = beforeDeleteHook.getAndSet(null);
            if (hook != null) hook.run();
            if (ifMatch == null || !ifMatch.equals(liveEtag.get())) {
                throw new IOException("412 Precondition Failed");
            }
            liveExists.set(false);
            return null;
        }).when(sardine).delete(eq(expectedUrl), anyMap());
        doThrow(new AssertionError("绝不允许调用不带 If-Match 的无条件 delete(url)"))
                .when(sardine).delete(eq(expectedUrl));

        WebDavClientFactory factory = mock(WebDavClientFactory.class);
        when(factory.create(isNull(), isNull())).thenReturn(sardine);
        when(factory.create(isNull(), isNull(), anyBoolean())).thenReturn(sardine);
        TemporaryFileService tempFiles = mock(TemporaryFileService.class);
        when(tempFiles.createStagingFile()).thenAnswer(inv -> {
            Path p = tempDir.resolve("dav-" + UUID.randomUUID() + ".tmp");
            Files.createFile(p);
            return p;
        });
        when(tempFiles.releaseFile(any())).thenAnswer(inv -> {
            Path p = inv.getArgument(0);
            if (p != null) Files.deleteIfExists(p);
            return null;
        });
        FileContentCache fileCache = mock(FileContentCache.class);
        when(fileCache.isEnabled()).thenReturn(false);

        var webdav = new WebDAVStorageAdapter(
                mock(SecretConfigValueResolver.class),
                mock(StorageCredentialPolicy.class),
                factory,
                tempFiles,
                fileCache);
        var node = StorageNode.builder().id(nodeId).name("webdav-test").providerType("WEBDAV")
                .connectionConfig("{\"url\":\"https://dav.example.test/dav\"}").build();
        var oldFile = AssetFile.builder()
                .id(oldFileId).assetId(assetId).storageNodeId(nodeId).remotePath(remotePath)
                .fileName("三体.txt").fileSize((long) origBytes.length).contentHash(origHash)
                .mediaCategory("BOOK").mediaFormat("TXT").mimeType("text/plain").publicationState("VALID")
                .mediaDetails(Map.of("assetRole", AssetRole.ORIGINAL_SOURCE.name())).build();

        var dbPresent = new AtomicBoolean(true);
        var publication = buildPublication(node, oldFile, webdav, tempFiles, dbPresent);
        var pending = List.of(new BookOriginalPublication.PendingPreviousOriginal(
                oldFileId, nodeId, remotePath, origHash, (long) origBytes.length));

        // ── 窗口 A：回读完成后、二次版本复核前，目标被换成同大小新文件（ETag v1 → v2） ──
        afterGetHook.set(() -> {
            liveBytes.set(swappedSameSizeBytes);
            liveEtag.set("\"etag-v2\"");
        });
        var exA = catchThrowableOfType(
                () -> publication.completePreviousOriginalCleanup(assetId, pending),
                BookOriginalPublication.OldOriginalCleanupException.class);
        assertThat(exA).isNotNull();
        assertThat(exA.getMessage()).contains("核验期间已变化");
        assertThat(exA.keepOldAvailable()).isTrue();
        assertThat(exA.items()).hasSize(1);
        assertThat(exA.items().get(0).kind()).isEqualTo(BookOriginalPublication.FailedCleanupItem.KIND_OBJECT_CHANGED);
        assertThat(deleteRequests.get()).isZero();
        assertThat(liveExists.get()).isTrue();
        assertThat(liveBytes.get()).isEqualTo(swappedSameSizeBytes);
        assertThat(dbPresent.get()).isTrue();

        // ── 窗口 B：二次版本复核也通过后、HTTP DELETE If-Match 到达前瞬间换包（服务端返回 412） ──
        liveBytes.set(origBytes);
        liveEtag.set("\"etag-v1\"");
        beforeDeleteHook.set(() -> {
            liveBytes.set(swappedSameSizeBytes);
            liveEtag.set("\"etag-v2\"");
        });
        var exB = catchThrowableOfType(
                () -> publication.completePreviousOriginalCleanup(assetId, pending),
                BookOriginalPublication.OldOriginalCleanupException.class);
        assertThat(exB).isNotNull();
        assertThat(exB.getMessage()).contains("删除前已变化");
        assertThat(exB.keepOldAvailable()).isTrue();
        assertThat(exB.items()).hasSize(1);
        assertThat(exB.items().get(0).kind()).isEqualTo(BookOriginalPublication.FailedCleanupItem.KIND_OBJECT_CHANGED);
        assertThat(deleteRequests.get()).isEqualTo(1);
        assertThat(lastIfMatchHeader.get()).isEqualTo("\"etag-v1\"");
        assertThat(liveExists.get()).isTrue();
        assertThat(liveBytes.get()).isEqualTo(swappedSameSizeBytes);
        assertThat(dbPresent.get()).isTrue();

        // ── 窗口 C：服务端不提供强 ETag（弱 ETag / 空）→ 拒绝删除，保留文件与登记，开放「保留旧件并完成」 ──
        liveBytes.set(origBytes);
        liveEtag.set("W/\"weak-etag\"");
        var exC = catchThrowableOfType(
                () -> publication.completePreviousOriginalCleanup(assetId, pending),
                BookOriginalPublication.OldOriginalCleanupException.class);
        assertThat(exC).isNotNull();
        assertThat(exC.getMessage()).contains("未提供可靠文件版本标识");
        assertThat(exC.keepOldAvailable()).isTrue();
        assertThat(exC.items()).hasSize(1);
        assertThat(exC.items().get(0).kind()).isEqualTo(BookOriginalPublication.FailedCleanupItem.KIND_UNSUPPORTED_SAFE_DELETE);
        assertThat(deleteRequests.get()).isEqualTo(1);
        assertThat(liveExists.get()).isTrue();
        assertThat(dbPresent.get()).isTrue();

        // ── 窗口 D：对象未变且提供强 ETag → 带 If-Match 条件删除成功并清理 DB 登记 ──
        liveBytes.set(origBytes);
        liveEtag.set("\"etag-v1\"");
        publication.completePreviousOriginalCleanup(assetId, pending);
        assertThat(deleteRequests.get()).isEqualTo(2);
        assertThat(lastIfMatchHeader.get()).isEqualTo("\"etag-v1\"");
        assertThat(liveExists.get()).isFalse();
        assertThat(dbPresent.get()).isFalse();
    }

    @Test
    void remoteAdapterWithoutConditionalDeleteOrStableIdKeepsFileAndRegistration() {
        UUID assetId = UUID.randomUUID();
        UUID nodeId = UUID.randomUUID();
        UUID oldFileId = UUID.randomUUID();
        String remotePath = "books/三体/三体.txt";
        byte[] origBytes = "S3旧原件正文".getBytes(StandardCharsets.UTF_8);
        String origHash = DigestUtil.computeBytesHash(origBytes);

        StorageAdapter s3Like = mock(StorageAdapter.class);
        when(s3Like.supports()).thenReturn("S3");
        when(s3Like.isLocalZeroCopy()).thenReturn(false);
        when(s3Like.isCloudStorage()).thenReturn(false);
        when(s3Like.supportsSourceMutation()).thenReturn(false);
        when(s3Like.inspectExistingTarget(any(), anyString(), any())).thenReturn(Optional.empty());
        when(s3Like.exists(any(), eq(remotePath))).thenReturn(true);

        var node = StorageNode.builder().id(nodeId).name("s3-test").providerType("S3").build();
        var oldFile = AssetFile.builder()
                .id(oldFileId).assetId(assetId).storageNodeId(nodeId).remotePath(remotePath)
                .fileName("三体.txt").fileSize((long) origBytes.length).contentHash(origHash)
                .mediaCategory("BOOK").mediaFormat("TXT").mimeType("text/plain").publicationState("VALID")
                .mediaDetails(Map.of("assetRole", AssetRole.ORIGINAL_SOURCE.name())).build();

        var dbPresent = new AtomicBoolean(true);
        var publication = buildPublication(node, oldFile, s3Like, mock(TemporaryFileService.class), dbPresent);
        var pending = List.of(new BookOriginalPublication.PendingPreviousOriginal(
                oldFileId, nodeId, remotePath, origHash, (long) origBytes.length));

        // 1) 文件存在但适配器无稳定对象标识且不支持条件删除 → 绝不调用无条件 delete，保留文件与登记，开放「保留旧件并完成」
        var exUnsupported = catchThrowableOfType(
                () -> publication.completePreviousOriginalCleanup(assetId, pending),
                BookOriginalPublication.OldOriginalCleanupException.class);
        assertThat(exUnsupported).isNotNull();
        assertThat(exUnsupported.getMessage()).contains("不支持将删除绑定到已核验对象版本");
        assertThat(exUnsupported.keepOldAvailable()).isTrue();
        assertThat(exUnsupported.items()).hasSize(1);
        assertThat(exUnsupported.items().get(0).kind()).isEqualTo(BookOriginalPublication.FailedCleanupItem.KIND_UNSUPPORTED_SAFE_DELETE);
        verify(s3Like, never()).delete(any(), anyString());
        verify(s3Like, never()).downloadToSandbox(any(), any(), anyString());
        assertThat(dbPresent.get()).isTrue();

        // 2) 连接/鉴权异常导致无法确认存在性 → 保留登记并报具体原因（属临时故障，不开放「保留旧件并完成」，应走重试清理）
        when(s3Like.exists(any(), eq(remotePath)))
                .thenThrow(new IllegalStateException("无法确认对象文件是否存在，请检查连接与权限"));
        var exTransient = catchThrowableOfType(
                () -> publication.completePreviousOriginalCleanup(assetId, pending),
                BookOriginalPublication.OldOriginalCleanupException.class);
        assertThat(exTransient).isNotNull();
        assertThat(exTransient.getMessage()).contains("无法确认对象文件是否存在");
        assertThat(exTransient.keepOldAvailable()).isFalse();
        assertThat(exTransient.items()).hasSize(1);
        assertThat(exTransient.items().get(0).kind()).isEqualTo(BookOriginalPublication.FailedCleanupItem.KIND_TRANSIENT);
        assertThat(dbPresent.get()).isTrue();

        // 3) 明确确认 404 不存在 → 安全清理旧登记
        when(s3Like.exists(any(), eq(remotePath))).thenReturn(false);
        publication.completePreviousOriginalCleanup(assetId, pending);
        assertThat(dbPresent.get()).isFalse();
    }

    private static BookOriginalPublication buildPublication(
            StorageNode node, AssetFile oldFile, StorageAdapter adapter,
            TemporaryFileService tempFiles, AtomicBoolean dbPresent) {
        StorageNodeRepository nodes = mock(StorageNodeRepository.class);
        when(nodes.findById(node.getId())).thenReturn(Optional.of(node));
        AssetFileRepository assetFiles = mock(AssetFileRepository.class);
        when(assetFiles.findById(oldFile.getId())).thenAnswer(inv -> dbPresent.get() ? Optional.of(oldFile) : Optional.empty());
        StorageAdapterRegistry adapters = mock(StorageAdapterRegistry.class);
        when(adapters.getAdapter(node.getProviderType())).thenReturn(adapter);

        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        when(jdbc.queryForObject(contains("FROM asset_attachments"), eq(Long.class), any(Object[].class))).thenReturn(0L);
        when(jdbc.queryForObject(contains("FROM asset_files f"), eq(Long.class), any(Object[].class))).thenReturn(0L);
        when(jdbc.queryForObject(contains("FROM cover_background_resources"), eq(Long.class), any(Object[].class))).thenReturn(0L);
        when(jdbc.queryForObject(contains("FROM collection_files cf"), eq(Long.class), any(Object[].class))).thenReturn(0L);
        when(jdbc.queryForObject(contains("FROM asset_files WHERE id = ?"), eq(Long.class), any(Object[].class)))
                .thenAnswer(inv -> dbPresent.get() ? 1L : 0L);
        when(jdbc.update(startsWith("DELETE FROM asset_files"), any(Object[].class))).thenAnswer(inv -> {
            dbPresent.set(false);
            return 1;
        });

        PlatformTransactionManager tx = new PlatformTransactionManager() {
            @Override public TransactionStatus getTransaction(TransactionDefinition def) { return new SimpleTransactionStatus(); }
            @Override public void commit(TransactionStatus status) {}
            @Override public void rollback(TransactionStatus status) {}
        };
        return new BookOriginalPublication(
                mock(BookFileSaveStage.class), tempFiles, mock(BookContentService.class),
                mock(PublicationPathRenderer.class), nodes, adapters, mock(BookTargetConflictReview.class),
                assetFiles, jdbc, tx);
    }
}
