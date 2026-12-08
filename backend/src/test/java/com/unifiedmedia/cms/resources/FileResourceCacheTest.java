package com.unifiedmedia.cms.resources;

import com.unifiedmedia.cms.pipeline.spi.FileContentCache.ContentIdentity;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;
import static org.assertj.core.api.Assertions.*;

class FileResourceCacheTest {
    @TempDir Path temp;
    private Path root;
    private FilesystemTemporaryFileService service;
    @BeforeEach void setup() { root = temp.resolve("resources"); service = restart(); }
    private FilesystemTemporaryFileService restart() { return new FilesystemTemporaryFileService(root.toString()); }
    private ContentIdentity identity(int id) { return new ContentIdentity(String.format("%064x", id), "book" + id + ".txt"); }
    private Path acquire(int id, String text) {
        return service.acquire(identity(id), path -> Files.writeString(path, text));
    }

    @Test void sameVersionDownloadsOnceButEachConsumerHasAnIndependentCopy() throws Exception {
        AtomicInteger loads = new AtomicInteger();
        Path a = service.acquire(identity(1), p -> { loads.incrementAndGet(); Files.writeString(p, "book"); });
        Path b = service.acquire(identity(1), p -> { loads.incrementAndGet(); Files.writeString(p, "wrong"); });
        assertThat(loads).hasValue(1); assertThat(a).isNotEqualTo(b);
        Files.writeString(a, "consumer changed only its copy");
        assertThat(Files.readString(b)).isEqualTo("book");
        service.releaseFile(a); service.releaseFile(b);
        Path c = service.acquire(identity(1), p -> { throw new AssertionError("cache miss"); });
        assertThat(Files.readString(c)).isEqualTo("book"); service.releaseFile(c);
    }
    @Test void changedRevisionDoesNotReuseOldContent() throws Exception {
        Path a = acquire(1, "old"), b = acquire(2, "new");
        assertThat(Files.readString(b)).isEqualTo("new");
        service.releaseFile(a); service.releaseFile(b);
        assertThat(service.cacheRecords()).hasSize(2);
    }
    @Test void clearAndRepeatedReturnCannotDeleteAnotherReadersCopy() throws Exception {
        Path a = acquire(1, "book"), b = acquire(1, "ignored");
        assertThat(service.clearCache(null).ignored()).isEqualTo(1);
        assertThat(a).exists(); assertThat(b).exists();
        service.releaseFile(a);
        assertThat(service.releaseFile(a).ignored()).isEqualTo(1);
        assertThat(Files.readString(b)).isEqualTo("book");
        assertThat(service.cacheRecords()).singleElement().extracting(r -> r.inUse()).isEqualTo(true);
        service.releaseFile(b); assertThat(service.cacheRecords()).isEmpty();
    }
    @Test void activeFilesAreProtectedAndCapacityIsEnforcedAtReturn() {
        service.configure(new FileCachePolicy(true, 3, true));
        Path a = acquire(1, "ab"); service.releaseFile(a);
        Path b = acquire(2, "large");
        assertThat(service.cacheRecords()).singleElement().extracting(r -> r.inUse()).isEqualTo(true);
        assertThat(b).exists();
        service.releaseFile(b); assertThat(b).doesNotExist(); assertThat(service.cacheRecords()).isEmpty();
    }
    @Test void selectedClearDoesNotDeleteUnrelatedCacheWorkspaceOriginalOrFinalOutput() throws Exception {
        Path original = Files.writeString(temp.resolve("original.txt"), "original");
        Path published = Files.writeString(temp.resolve("book.epub"), "final");
        Path workspace = service.createWorkspaceFile(UUID.randomUUID(), "work.epub");
        Path a = acquire(1, "a"), b = acquire(2, "b"); service.releaseFile(a); service.releaseFile(b);
        UUID id = service.cacheRecords().stream().filter(r -> r.displayName().equals("book1.txt")).findFirst().orElseThrow().id();
        assertThat(service.clearCache(Set.of(id)).deleted()).isEqualTo(1);
        assertThat(service.cacheRecords()).singleElement().extracting(r -> r.displayName()).isEqualTo("book2.txt");
        assertThat(original).exists(); assertThat(published).exists(); assertThat(workspace).exists();
    }
    @Test void disabledCacheNeverReusesOrRetainsDownloads() {
        service.configure(new FileCachePolicy(false, 100, true));
        AtomicInteger loads = new AtomicInteger();
        for (int i = 0; i < 2; i++) {
            Path file = service.acquire(identity(1), p -> { loads.incrementAndGet(); Files.writeString(p, "book"); });
            service.releaseFile(file); assertThat(file).doesNotExist();
        }
        assertThat(loads).hasValue(2); assertThat(service.cacheRecords()).isEmpty();
    }
    @Test void readyContentAndOwnershipSurviveServiceRestart() throws Exception {
        Path file = acquire(1, "book"); service.releaseFile(file);
        UUID keep = UUID.randomUUID(), release = UUID.randomUUID();
        Path protectedFile = service.createWorkspaceFile(keep, "retry.epub");
        Path completed = service.createWorkspaceFile(release, "done.epub");
        Path staged = service.createStagingFile();
        Path unrelated = Files.writeString(staged.resolveSibling("unregistered.txt"), "keep");
        service = restart();
        var recovery = service.recover(release::equals);
        assertThat(recovery.deleted()).isEqualTo(2);
        assertThat(protectedFile).exists(); assertThat(completed).doesNotExist(); assertThat(staged).doesNotExist();
        assertThat(unrelated).exists();
        Path reused = service.acquire(identity(1), p -> { throw new AssertionError("lost durable cache"); });
        assertThat(Files.readString(reused)).isEqualTo("book"); service.releaseFile(reused);
        assertThat(service.recover(release::equals).deleted()).isZero();
    }
    @Test void partialFillIsNotRecognizedAsReadyAfterRestart() throws Exception {
        ResourceFileLedger ledger = new ResourceFileLedger(Files.createDirectories(root).toRealPath());
        UUID id = UUID.randomUUID(); long now = System.currentTimeMillis();
        var entry = new ResourceFileLedger.Entry(1, id, ResourceFileLedger.Kind.CACHE, null, "resource-" + id + ".tmp",
                identity(1).opaqueKey(), "book.txt", ResourceFileLedger.State.FILLING, now, now, 1, null, false);
        ledger.checkedDirectory(root.toRealPath().resolve("staging")); ledger.save(entry);
        Path partial = Files.writeString(entry.resolve(root.toRealPath()), "partial");
        assertThat(restart().recover(owner -> false).deleted()).isEqualTo(1); assertThat(partial).doesNotExist();
    }
    @Test void cacheTamperingFailsIntegrityCheckAndReloads() throws Exception {
        Path file = acquire(1, "correct"); service.releaseFile(file);
        UUID id = service.cacheRecords().get(0).id();
        Files.writeString(root.resolve("staging/resource-" + id + ".tmp"), "changed");
        AtomicInteger reloads = new AtomicInteger();
        Path fresh = service.acquire(identity(1), p -> { reloads.incrementAndGet(); Files.writeString(p, "fresh"); });
        assertThat(reloads).hasValue(1); assertThat(Files.readString(fresh)).isEqualTo("fresh"); service.releaseFile(fresh);
    }
    @Test void concurrentReadersUseOneRemoteFillAndReturnSafely() throws Exception {
        ExecutorService executor = Executors.newFixedThreadPool(8);
        try {
            CyclicBarrier start = new CyclicBarrier(8); AtomicInteger loads = new AtomicInteger();
            List<Future<Path>> futures = new ArrayList<>();
            for (int i = 0; i < 8; i++) futures.add(executor.submit(() -> {
                start.await(5, TimeUnit.SECONDS);
                return service.acquire(identity(1), p -> { loads.incrementAndGet(); Files.writeString(p, "shared"); });
            }));
            Set<Path> paths = new HashSet<>();
            for (Future<Path> future : futures) paths.add(future.get(10, TimeUnit.SECONDS));
            assertThat(loads).hasValue(1); assertThat(paths).hasSize(8);
            service.clearCache(null);
            for (Path path : paths) { assertThat(Files.readString(path)).isEqualTo("shared"); service.releaseFile(path); }
            assertThat(service.cacheRecords()).isEmpty();
        } finally { executor.shutdownNow(); assertThat(executor.awaitTermination(5, TimeUnit.SECONDS)).isTrue(); }
    }
    @Test void clearDuringFillDoesNotRestoreCacheFromLateResponse() throws Exception {
        ExecutorService executor = Executors.newSingleThreadExecutor();
        CountDownLatch entered = new CountDownLatch(1), proceed = new CountDownLatch(1);
        try {
            Future<Path> future = executor.submit(() -> service.acquire(identity(1), path -> {
                entered.countDown(); if (!proceed.await(5, TimeUnit.SECONDS)) throw new IllegalStateException("test timeout");
                Files.writeString(path, "late");
            }));
            assertThat(entered.await(5, TimeUnit.SECONDS)).isTrue();
            assertThat(service.clearCache(null).ignored()).isEqualTo(1);
            proceed.countDown(); Path file = future.get(10, TimeUnit.SECONDS);
            assertThat(Files.readString(file)).isEqualTo("late");
            service.releaseFile(file); assertThat(service.cacheRecords()).isEmpty();
        } finally { proceed.countDown(); executor.shutdownNow(); assertThat(executor.awaitTermination(5, TimeUnit.SECONDS)).isTrue(); }
    }
    @Test void loadingFailureLeavesNoUsableCacheAndDoesNotLeakMessage() {
        assertThatThrownBy(() -> service.acquire(identity(1), p -> { Files.writeString(p, "partial"); throw new Exception("fixture-private-value"); }))
                .hasMessage("文件副本取得失败").hasMessageNotContaining("fixture-private-value");
        assertThat(service.cacheRecords()).isEmpty();
    }
    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.EnumSource(com.unifiedmedia.cms.storage.spi.StorageProviderException.Code.class)
    void typedStorageFailureSurvivesCacheCleanup(com.unifiedmedia.cms.storage.spi.StorageProviderException.Code code) {
        var failure = new com.unifiedmedia.cms.storage.spi.StorageProviderException(code, 17);
        assertThatThrownBy(() -> service.acquire(identity(1), path -> {
            Files.writeString(path, "partial"); throw failure;
        })).isSameAs(failure);
        assertThat(service.cacheRecords()).isEmpty();
        Path retry = acquire(1, "complete");
        assertThat(service.cacheRecords()).hasSize(1);
        service.releaseFile(retry);
    }
    @Test void cleanupFailureRetainsIndexForRetry() throws Exception {
        Path file = acquire(1, "book"); service.clearCache(null);
        Path original = Files.writeString(temp.resolve("original.txt"), "original");
        Files.delete(file); Files.createSymbolicLink(file, original);
        assertThat(service.releaseFile(file).failed()).isEqualTo(1);
        assertThat(Files.readString(original)).isEqualTo("original");
        Files.delete(file); Files.createFile(file);
        assertThat(service.retryCleanup(owner -> false).complete()).isTrue();
        assertThat(service.cacheRecords()).isEmpty(); assertThat(original).exists();
    }
    @Test void corruptIndexCannotTriggerDeletionOrExposeItsRawContent() throws Exception {
        Path file = service.createStagingFile();
        Path index;
        try (var paths = Files.list(root.resolve(".index"))) { index = paths.filter(p -> p.toString().endsWith(".json")).findFirst().orElseThrow(); }
        Files.writeString(index, "{\"fixture-private-value\":\"../outside\"}");
        assertThatThrownBy(() -> restart().recover(owner -> true)).hasMessage("临时资源登记无法读取，请检查资源目录");
        assertThat(file).exists();
    }
    @Test void symlinkInWorkspaceAncestorIsRejectedWithoutCreatingOutsideDirectories() throws Exception {
        service.createStagingFile();
        Path outside = Files.createDirectory(temp.resolve("outside"));
        Files.createSymbolicLink(root.resolve("workspaces"), outside);
        assertThatThrownBy(() -> service.createWorkspaceFile(UUID.randomUUID(), "book.epub"))
                .hasMessage("无法创建临时资源文件");
        try (var paths = Files.list(outside)) { assertThat(paths.count()).isZero(); }
    }
    @Test void missingWorkspaceDirectoryIsPrunedWithoutFalselyCountingDeletion() throws Exception {
        UUID owner = UUID.randomUUID(); Path file = service.createWorkspaceFile(owner, "book.epub");
        Files.delete(file); Files.delete(file.getParent());
        assertThat(service.releaseWorkspace(owner).deleted()).isZero();
        assertThat(service.releaseWorkspace(owner).failed()).isZero();
    }
    @Test void policyDefaultsAndInvalidCapacityAreExplicit() {
        assertThat(service.policy()).isEqualTo(new FileCachePolicy(true, 1073741824L, true));
        assertThatThrownBy(() -> new FileCachePolicy(true, 0, true)).isInstanceOf(IllegalArgumentException.class);
    }
    @Test void failureCleanupCannotRemoveAnOutsideEmptyOwnerDirectoryThroughSymlink() throws Exception {
        service.createStagingFile(); UUID owner = UUID.randomUUID();
        Path outside = Files.createDirectory(temp.resolve("outside"));
        Path outsideOwner = Files.createDirectory(outside.resolve(owner.toString()));
        Files.createSymbolicLink(root.resolve("workspaces"), outside);
        assertThatThrownBy(() -> service.createWorkspaceFile(owner, "book.epub")).isInstanceOf(IllegalStateException.class);
        assertThat(outsideOwner).exists();
    }
    @Test void aRegisteredFileReplacedWithDirectoryIsNotDeleted() throws Exception {
        Path file = service.createStagingFile(); Files.delete(file); Files.createDirectory(file);
        assertThat(service.releaseFile(file).failed()).isEqualTo(1); assertThat(file).isDirectory();
    }
    @Test void failedStatusQueryRetainsRecoveryFilesInsteadOfGuessingTheyAreUnused() {
        UUID owner = UUID.randomUUID(); Path file = service.createWorkspaceFile(owner, "retry.epub");
        service = restart();
        assertThat(service.recover(id -> { throw new IllegalStateException("fixture DB unavailable"); }).ignored()).isEqualTo(1);
        assertThat(file).exists();
    }
}
