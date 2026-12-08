package com.unifiedmedia.cms.pipeline.storage;

import com.unifiedmedia.cms.entity.StorageNode;
import com.unifiedmedia.cms.pipeline.core.VfsFile;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.UUID;

import static org.assertj.core.api.Assertions.*;

/** 真实临时文件验证，不接触用户目录和外部文件源。 */
class LocalStorageAdapterBoundaryTest {
    @TempDir Path temp;
    private LocalStorageAdapter adapter;
    private com.unifiedmedia.cms.resources.LocalWriteStagingService writes;
    private StorageNode node;
    private Path root;
    private Path source;

    @BeforeEach
    void setup() throws Exception {
        writes=new com.unifiedmedia.cms.resources.LocalWriteStagingService(temp.resolve("temporary").toString());
        adapter=new LocalStorageAdapter(writes);
        root = Files.createDirectory(temp.resolve("library"));
        source = Files.writeString(root.resolve("source.txt"), "fixture content");
        node = StorageNode.builder().id(UUID.randomUUID()).providerType("LOCAL")
                .build();
    }

    @org.junit.jupiter.api.AfterEach void closeWrites() { writes.close(); }

    @Test void sourceRenameNeverOverwritesAndDeleteRejectsChangedFileOrLinks()throws Exception{
        var revision=adapter.sourceRevision(node,source.toString());
        Path target=Files.writeString(root.resolve("occupied.txt"),"do not replace");
        assertThatThrownBy(()->adapter.renameSource(node,source.toString(),target.toString(),revision)).hasMessageContaining("同名");
        assertThat(Files.readString(target)).isEqualTo("do not replace");assertThat(Files.exists(source)).isTrue();
        Path renamed=root.resolve("新名称.txt");adapter.renameSource(node,source.toString(),renamed.toString(),revision);
        assertThat(Files.exists(source)).isFalse();assertThat(Files.readString(renamed)).isEqualTo("fixture content");
        var before=adapter.sourceRevision(node,renamed.toString());Files.writeString(renamed,"changed bytes");
        assertThatThrownBy(()->adapter.deleteSource(node,renamed.toString(),before)).hasMessageContaining("变化");
        Path link=Files.createSymbolicLink(root.resolve("alias.txt"),renamed);
        assertThatThrownBy(()->adapter.sourceRevision(node,link.toString())).hasMessageContaining("符号链接");
        assertThatThrownBy(()->adapter.sourceRevision(node,root.toString())).hasMessageContaining("目录");
        adapter.deleteSource(node,renamed.toString(),adapter.sourceRevision(node,renamed.toString()));assertThat(Files.exists(renamed)).isFalse();
    }

    @Test
    void emptyDirectoryAndMissingDirectoryAreNotTheSameResult() throws Exception {
        Path empty = Files.createDirectory(root.resolve("empty"));
        assertThat(adapter.listFiles(node, empty.toString())).isEmpty();
        // A05：不存在的目录必须以稳定的 NOT_FOUND 码上报，界面据此才能安全回退到根目录；
        // 权限/连接类失败仍走其它分支并保留用户当前目录。
        assertThatThrownBy(() -> adapter.listFiles(node, root.resolve("missing").toString()))
                .isInstanceOf(com.unifiedmedia.cms.storage.spi.StorageProviderException.class)
                .satisfies(failure -> assertThat(((com.unifiedmedia.cms.storage.spi.StorageProviderException) failure).code())
                        .isEqualTo(com.unifiedmedia.cms.storage.spi.StorageProviderException.Code.NOT_FOUND))
                .hasMessageContaining("不存在");
        assertThat(adapter.listFiles(node, root.toString())).filteredOn(f -> !f.isDirectory())
                .singleElement().satisfies(file -> {
                    assertThat(file.getSize()).isEqualTo(15L);
                    assertThat(file.getLastModifiedTime()).isPositive();
                });
    }

    @Test
    void listingKeepsVirtualAndAbsoluteDirectorySemantics() throws Exception {
        Path folder = Files.createDirectory(root.resolve("books"));
        Files.writeString(folder.resolve("book.txt"), "fixture");
        assertThatThrownBy(() -> adapter.listFiles(node, "books")).isInstanceOf(IllegalArgumentException.class);
        assertThat(adapter.listFiles(node, folder.toString())).hasSize(1);
        assertThat(adapter.listFiles(node, folder.toRealPath().toString())).hasSize(1);
    }

    @Test
    void relativePathsCannotBeInterpretedAgainstAnyDefaultDirectory() {
        assertThatThrownBy(() -> adapter.listFiles(node, "books")).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> adapter.uploadFromSandbox(node, source, "/"))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void relativeTraversalIsRejected() {
        assertThatThrownBy(() -> adapter.listFiles(node, "../"))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> adapter.exists(node, "../outside.txt"))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void independentlySelectedDirectoryRemainsReadableAndWritable() throws Exception {
        Path sibling = Files.createDirectory(temp.resolve("library-extra"));
        Path outside = Files.writeString(sibling.resolve("outside.txt"), "protected");
        assertThat(adapter.downloadToSandbox(node, VfsFile.builder().remotePath(outside.toString()).build(), "test"))
                .isEqualTo(outside);
        adapter.uploadFromSandbox(node, source, sibling.resolve("copy.txt").toString());
        assertThat(Files.readString(outside)).isEqualTo("protected");
        assertThat(Files.readString(sibling.resolve("copy.txt"))).isEqualTo("fixture content");
    }

    @Test
    void absoluteSymlinkParentUsesOperatingSystemPermissions() throws Exception {
        Path outside = Files.createDirectory(temp.resolve("outside"));
        Files.createSymbolicLink(root.resolve("link"), outside);
        adapter.uploadFromSandbox(node, source, root.resolve("link/new/file.txt").toString());
        assertThat(Files.readString(outside.resolve("new/file.txt"))).isEqualTo("fixture content");
    }

    @Test
    void symbolicSourceCanBeReadWithoutAnArtificialRoot() throws Exception {
        Path outside = Files.writeString(temp.resolve("outside.txt"), "fixture outside");
        Path link = Files.createSymbolicLink(root.resolve("link.txt"), outside);
        assertThat(Files.readString(adapter.downloadToSandbox(node,
                VfsFile.builder().remotePath(link.toString()).build(), "test"))).isEqualTo("fixture outside");
        assertThat(adapter.listFiles(node, root.toString())).hasSize(2);
    }

    @Test
    void brokenSymbolicChildDoesNotHideReadableSiblings() throws Exception {
        Files.createSymbolicLink(root.resolve("broken"), temp.resolve("missing-target"));
        Path folder = Files.createDirectory(root.resolve("readable"));
        assertThat(adapter.listFiles(node, root.toString()))
                .extracting(VfsFile::getRemotePath)
                .containsExactlyInAnyOrder(source.toRealPath().toString(), folder.toRealPath().toString());
    }

    @Test
    void directorySymlinkIsBrowsableWithoutRecursivelyScanningItsChildren() throws Exception {
        Path folder = Files.createDirectory(temp.resolve("elsewhere"));
        Files.writeString(folder.resolve("child.txt"), "fixture");
        Files.createSymbolicLink(root.resolve("directory-link"), folder);
        var entries = adapter.listFiles(node, root.toString());
        assertThat(entries).hasSize(2);
        assertThat(entries).filteredOn(VfsFile::isDirectory)
                .extracting(VfsFile::getRemotePath).containsExactly(folder.toRealPath().toString());
        assertThat(adapter.listFiles(node, folder.toRealPath().toString())).hasSize(1);
    }

    @ParameterizedTest
    @ValueSource(strings = {"rename", "copy", "hardlink", "symlink"})
    void operationsRejectOutsideTargetWithoutChangingSource(String operation) throws Exception {
        Path outside = Path.of("../outside.txt");
        assertThatThrownBy(() -> operate(operation, source.toString(), outside.toString()))
                .isInstanceOf(IllegalArgumentException.class);
        assertThat(Files.readString(source)).isEqualTo("fixture content");
        assertThat(outside).doesNotExist();
    }

    @ParameterizedTest
    @ValueSource(strings = {"rename", "copy", "hardlink", "symlink", "upload"})
    void readonlyNodeRejectsEveryWrite(String operation) {
        node.setIsReadonly(true);
        assertThatThrownBy(() -> operate(operation, "source.txt", "result.txt"))
                .isInstanceOf(IllegalStateException.class);
        assertThat(root.resolve("result.txt")).doesNotExist();
    }

    @Test
    void maintainingNodeRejectsWrite() {
        node.setIsMaintaining(true);
        assertThatThrownBy(() -> adapter.copyTo(node, "source.txt", "result.txt"))
                .isInstanceOf(IllegalStateException.class);
    }

    @Test
    void canonicalSourcePathRemainsValid() throws Exception {
        Path result = adapter.downloadToSandbox(node,
                VfsFile.builder().remotePath(source.toRealPath().toString()).build(), "test");
        assertThat(result).isEqualTo(source.toRealPath());
    }

    @Test
    void writableNodeCanCreateNewRootAndNestedTarget() throws Exception {
        Path newRoot = temp.resolve("new-library");
        adapter.uploadFromSandbox(node, source, newRoot.resolve("books/result.txt").toString());
        assertThat(Files.readString(newRoot.resolve("books/result.txt"))).isEqualTo("fixture content");
    }

    @ParameterizedTest
    @ValueSource(strings = {"hardlink", "symlink"})
    void linkingToSameSourceDoesNotDeleteIt(String operation) throws Exception {
        operate(operation, source.toString(), source.toString());
        assertThat(Files.readString(source)).isEqualTo("fixture content");
    }

    @ParameterizedTest
    @ValueSource(strings = {"hardlink", "symlink"})
    void linkingMissingSourceToItselfIsNotSuccess(String operation) {
        assertThatThrownBy(() -> operate(operation, root.resolve("missing.txt").toString(), root.resolve("missing.txt").toString()))
                .isInstanceOf(RuntimeException.class);
        assertThat(root.resolve("missing.txt")).doesNotExist();
    }

    @Test
    void normalRenameMovesOnlyRequestedFile() throws Exception {
        adapter.rename(node, source.toString(), root.resolve("nested/result.txt").toString());
        assertThat(source).doesNotExist();
        assertThat(Files.readString(root.resolve("nested/result.txt"))).isEqualTo("fixture content");
    }

    @ParameterizedTest
    @ValueSource(strings = {"hardlink", "symlink"})
    void failedLinkCreationPreservesExistingDestination(String operation) throws Exception {
        Path target = Files.writeString(root.resolve("target.txt"), "previous usable result");
        assertThatThrownBy(() -> operate(operation, root.resolve("missing.txt").toString(), root.resolve("target.txt").toString()))
                .isInstanceOf(RuntimeException.class);
        assertThat(Files.readString(target)).isEqualTo("previous usable result");
        try (var paths = Files.list(root)) {
            assertThat(paths.map(p -> p.getFileName().toString()).toList())
                    .noneMatch(name -> name.startsWith(".link-"));
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"copy", "hardlink", "symlink"})
    void normalOperationsKeepWorking(String operation) throws Exception {
        operate(operation, source.toString(), root.resolve("nested/result.txt").toString());
        assertThat(Files.readString(root.resolve("nested/result.txt"))).isEqualTo("fixture content");
        assertThat(Files.readString(source)).isEqualTo("fixture content");
    }

    private void operate(String operation, String from, String to) {
        switch (operation) {
            case "rename" -> adapter.rename(node, from, to);
            case "copy" -> adapter.copyTo(node, from, to);
            case "hardlink" -> adapter.hardlink(node, from, to);
            case "symlink" -> adapter.symlink(node, from, to);
            case "upload" -> adapter.uploadFromSandbox(node, source, to);
            default -> throw new IllegalArgumentException("unknown test operation");
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"copy", "upload"})
    void replacingHardlinkedTargetDoesNotRewriteUserOriginal(String operation) throws Exception {
        Path original = Files.writeString(root.resolve("user-original.txt"), "old usable content");
        Path target = Files.createLink(root.resolve("result.txt"), original);
        operate(operation, source.toString(), target.toString());
        assertThat(Files.readString(original)).isEqualTo("old usable content");
        assertThat(Files.readString(target)).isEqualTo("fixture content");
        assertThat(Files.isSameFile(original, target)).isFalse();
        assertNoPendingWrites();
    }

    @ParameterizedTest
    @ValueSource(strings = {"copy", "upload"})
    void replacingSymlinkDoesNotRewriteItsReferent(String operation) throws Exception {
        Path original = Files.writeString(root.resolve("user-original.txt"), "protected original");
        Path target = Files.createSymbolicLink(root.resolve("result.txt"), original);
        operate(operation, source.toString(), target.toString());
        assertThat(Files.readString(original)).isEqualTo("protected original");
        assertThat(Files.isSymbolicLink(target)).isFalse();
        assertThat(Files.readString(target)).isEqualTo("fixture content");
        assertNoPendingWrites();
    }

    @ParameterizedTest
    @ValueSource(strings = {"copy", "upload"})
    void missingInputPreservesExistingFileAndDoesNotLeakPath(String operation) throws Exception {
        Path target = Files.writeString(root.resolve("result.txt"), "old usable content");
        Files.delete(source); // only this test's own fixture
        assertThatThrownBy(() -> operate(operation, source.toString(), target.toString()))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageNotContaining(root.toString())
                .hasCause(null);
        assertThat(Files.readString(target)).isEqualTo("old usable content");
        assertNoPendingWrites();
    }

    @ParameterizedTest
    @ValueSource(strings = {"copy", "upload"})
    void sameFileAndHardlinkAliasAreSafeNoOps(String operation) throws Exception {
        Path alias = Files.createLink(root.resolve("alias.txt"), source);
        operate(operation, source.toString(), source.toString());
        operate(operation, source.toString(), alias.toString());
        assertThat(Files.isSameFile(source, alias)).isTrue();
        assertThat(Files.readString(source)).isEqualTo("fixture content");
        assertNoPendingWrites();
    }

    @ParameterizedTest
    @ValueSource(strings = {"copy", "upload"})
    void directoryDestinationIsNotReplacedEvenWhenEmpty(String operation) throws Exception {
        Path target = Files.createDirectory(root.resolve("result"));
        assertThatThrownBy(() -> operate(operation, source.toString(), target.toString()))
                .isInstanceOf(IllegalStateException.class);
        assertThat(target).isDirectory();
        assertThat(Files.readString(source)).isEqualTo("fixture content");
        assertNoPendingWrites();
    }

    @ParameterizedTest
    @ValueSource(strings = {"copy", "upload"})
    void existingRegularFileIsReplacedWithVerifiedBytes(String operation) throws Exception {
        Path target = Files.writeString(root.resolve("result.txt"), "old usable content");
        operate(operation, source.toString(), target.toString());
        assertThat(Files.readAllBytes(target)).containsExactly(Files.readAllBytes(source));
        assertNoPendingWrites();
    }

    @Test
    void existsDistinguishesConfirmedAbsentFromInaccessibleDirectory() throws Exception {
        Path missing = root.resolve("definitely-absent.txt");
        assertThat(adapter.exists(node, missing.toString())).isFalse();

        Path lockedDir = Files.createDirectory(root.resolve("locked-dir"));
        Path hiddenFile = Files.writeString(lockedDir.resolve("inside.txt"), "secret-content");
        assertThat(adapter.exists(node, hiddenFile.toString())).isTrue();

        var noAccess = java.nio.file.attribute.PosixFilePermissions.fromString("---------");
        var normal = java.nio.file.attribute.PosixFilePermissions.fromString("rwxr-xr-x");
        Files.setPosixFilePermissions(lockedDir, noAccess);
        try {
            assertThatThrownBy(() -> adapter.exists(node, hiddenFile.toString()))
                    .isInstanceOf(IllegalStateException.class)
                    .hasMessageContaining("无法确认本地文件是否存在");
        } finally {
            Files.setPosixFilePermissions(lockedDir, normal);
        }
        assertThat(adapter.exists(node, hiddenFile.toString())).isTrue();
    }

    private void assertNoPendingWrites() throws Exception {
        try (var paths = Files.walk(temp)) {
            assertThat(paths.map(p -> p.getFileName().toString()).toList())
                    .noneMatch(name -> name.startsWith(".cms-write-"));
        }
    }
}
