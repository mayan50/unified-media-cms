package com.unifiedmedia.cms.library.service;

import com.unifiedmedia.cms.entity.LibraryScanJob;
import com.unifiedmedia.cms.entity.StorageNode;
import com.unifiedmedia.cms.library.model.LibraryEnums;
import com.unifiedmedia.cms.library.service.CollectionGroupingHeuristic.DiscoveredFile;
import com.unifiedmedia.cms.pipeline.core.DigestUtil;
import com.unifiedmedia.cms.pipeline.core.StorageAdapter;
import com.unifiedmedia.cms.pipeline.storage.LocalStorageAdapter;
import com.unifiedmedia.cms.pipeline.storage.StorageAdapterRegistry;
import com.unifiedmedia.cms.resources.LocalWriteStagingService;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * 四轮返工（Standards P1）回归：来源与目标指向同一物理文件时，MOVE 不得删除这份唯一副本。
 * 旧实现把来源本身判为“复用的既有有效目标”跳过复制，却仍执行来源清理，唯一副本消失且返回成功。
 * <p>
 * 本类全部使用生产级 {@link LocalStorageAdapter} 与真实临时文件，断言最终留在磁盘上的有效字节，
 * 而不只是状态字段或删除调用次数；另用受控代理（受控模拟，非真实云）覆盖远端逻辑别名口径。
 * A3/B2 的来源变化保护与不同物理文件的正常 MOVE 必须同时保留。
 */
class SelfTargetMoveProtectionRegressionTest {

    private static final String OLD_BYTES = "old archived bytes\n";
    private static final String NEW_BYTES = "NEW USER CONTENT NEVER ARCHIVED\n";

    private Object invokeTransfer(StorageAdapter adapter, Path workDir, String ingestMode,
                                  String sourceAbsolutePath, String plannedSha) throws Exception {
        return invokeTransfer(adapter, workDir, ingestMode, sourceAbsolutePath, plannedSha, "LOCAL");
    }

    private Object invokeTransfer(StorageAdapter adapter, Path workDir, String ingestMode,
                                  String sourceAbsolutePath, String plannedSha,
                                  String providerType) throws Exception {
        StorageAdapterRegistry registry = new StorageAdapterRegistry(List.of(adapter));
        var ctor = LibraryScanItemProcessor.class.getConstructors()[0];
        Object[] args = new Object[ctor.getParameterCount()];
        args[0] = registry;
        Object processor = ctor.newInstance(args);
        setField(processor, "adapterRegistry", registry);

        StorageNode node = StorageNode.builder()
                .id(UUID.randomUUID()).providerType(providerType).name("c4-probe").isReadonly(false).build();
        LibraryScanJob job = LibraryScanJob.builder()
                .ingestMode(ingestMode)
                .targetRoot(workDir.resolve("target").toString())
                .build();
        Path source = Path.of(sourceAbsolutePath);
        DiscoveredFile file = new DiscoveredFile("source.txt", sourceAbsolutePath, "source.txt",
                Files.size(source), plannedSha, "c4-probe");
        Method transferOne = LibraryScanItemProcessor.class.getDeclaredMethod(
                "transferOne", LibraryScanJob.class, Map.class, DiscoveredFile.class,
                StorageNode.class, StorageNode.class);
        transferOne.setAccessible(true);
        return transferOne.invoke(processor, job,
                Map.of("workDisplayName", "work", "groupDisplayName", "group"), file, node, node);
    }

    private static void setField(Object target, String name, Object value) throws Exception {
        var field = LibraryScanItemProcessor.class.getDeclaredField(name);
        field.setAccessible(true);
        field.set(target, value);
    }

    private static Object component(Object record, String name) {
        if (record == null) return null;
        for (var c : record.getClass().getRecordComponents()) {
            if (c.getName().equals(name)) {
                c.getAccessor().setAccessible(true);
                try { return c.getAccessor().invoke(record); } catch (Exception e) { return null; }
            }
        }
        return null;
    }

    private Path archivedTarget(Path workDir) {
        return workDir.resolve("target/work/group/source.txt");
    }

    private StorageAdapter realLocalAdapter(Path workDir) {
        LocalWriteStagingService staging =
                new LocalWriteStagingService(workDir.resolve("write-ledger").toString());
        return new LocalStorageAdapter(staging);
    }

    /** 场景 1：来源绝对路径就是计算出的目标路径，MOVE 必须原地登记并保留唯一副本的完整字节。 */
    @Test
    void sameAbsolutePathSourceAndTargetMovesRegistersInPlaceAndKeepsOnlyCopy(@TempDir Path workDir) throws Exception {
        Path target = archivedTarget(workDir);
        Files.createDirectories(target.getParent());
        Path source = target; // 来源本来就位于归档位置
        Files.writeString(source, OLD_BYTES);
        String plannedSha = DigestUtil.computeContentHash(source);

        Object result = invokeTransfer(realLocalAdapter(workDir), workDir,
                LibraryEnums.IngestMode.MOVE, source.toString(), plannedSha);

        assertThat(Files.exists(source)).isTrue();
        assertThat(Files.readString(source)).isEqualTo(OLD_BYTES);
        assertThat(Files.exists(target)).isTrue();
        assertThat(DigestUtil.computeContentHash(target)).isEqualTo(plannedSha);
        assertThat((String) component(result, "sourceCleanup")).isEqualTo("NOT_REQUIRED");
        assertThat((String) component(result, "sourceCleanupReason")).contains("同一物理文件");
        assertThat((boolean) component(result, "reusedExistingTarget")).isTrue();
        assertThat((boolean) component(result, "samePhysicalSourceTarget")).isTrue();
        assertThat((String) component(result, "remotePath")).isEqualTo(target.normalize().toString());
    }

    /** 场景 2a：来源是同一 inode 的硬链接别名，路径字符串不同但真实文件身份相同。 */
    @Test
    void hardlinkAliasResolvesToSamePhysicalFileAndIsNotDeleted(@TempDir Path workDir) throws Exception {
        Path target = archivedTarget(workDir);
        Files.createDirectories(target.getParent());
        Files.writeString(target, OLD_BYTES);
        String plannedSha = DigestUtil.computeContentHash(target);
        Path hardlinkDir = Files.createDirectories(workDir.resolve("hardlink-alias"));
        Path aliasedSource = hardlinkDir.resolve("source.txt");
        Files.createLink(aliasedSource, target);
        assertThat(Files.isSameFile(aliasedSource, target)).isTrue();

        Object result = invokeTransfer(realLocalAdapter(workDir), workDir,
                LibraryEnums.IngestMode.MOVE, aliasedSource.toString(), plannedSha);

        assertThat(Files.exists(target)).isTrue();
        assertThat(Files.readString(target)).isEqualTo(OLD_BYTES);
        assertThat(Files.exists(aliasedSource)).isTrue();
        assertThat((String) component(result, "sourceCleanup")).isEqualTo("NOT_REQUIRED");
        assertThat((boolean) component(result, "samePhysicalSourceTarget")).isTrue();
    }

    /** 场景 2b：合法符号链接别名指向同一真实文件，按文件身份而非显示字符串判定。 */
    @Test
    void symlinkAliasResolvesToSamePhysicalFileAndIsNotDeleted(@TempDir Path workDir) throws Exception {
        Path target = archivedTarget(workDir);
        Files.createDirectories(target.getParent());
        Files.writeString(target, OLD_BYTES);
        String plannedSha = DigestUtil.computeContentHash(target);
        Path aliasDir = Files.createSymbolicLink(workDir.resolve("alias-link"), workDir.resolve("target"));
        Path aliasedSource = aliasDir.resolve("work/group/source.txt");
        assertThat(Files.isSameFile(aliasedSource, target)).isTrue();

        Object result = invokeTransfer(realLocalAdapter(workDir), workDir,
                LibraryEnums.IngestMode.MOVE, aliasedSource.toString(), plannedSha);

        assertThat(Files.exists(target)).isTrue();
        assertThat(Files.readString(target)).isEqualTo(OLD_BYTES);
        assertThat((String) component(result, "sourceCleanup")).isEqualTo("NOT_REQUIRED");
        assertThat((boolean) component(result, "samePhysicalSourceTarget")).isTrue();
    }

    /** 场景 3：不同物理文件、相同内容仍按 B2 口径复用目标并正常 MOVE 清理来源，磁盘只留归档副本。 */
    @Test
    void differentPhysicalFilesSameContentStillReuseAndMoveCleansSource(@TempDir Path workDir) throws Exception {
        Path source = workDir.resolve("source.txt");
        Files.writeString(source, OLD_BYTES);
        Path target = archivedTarget(workDir);
        Files.createDirectories(target.getParent());
        Files.writeString(target, OLD_BYTES);
        String plannedSha = DigestUtil.computeContentHash(source);

        Object result = invokeTransfer(realLocalAdapter(workDir), workDir,
                LibraryEnums.IngestMode.MOVE, source.toString(), plannedSha);

        assertThat(Files.exists(source)).isFalse();
        assertThat(Files.exists(target)).isTrue();
        assertThat(Files.readString(target)).isEqualTo(OLD_BYTES);
        assertThat((String) component(result, "sourceCleanup")).isEqualTo("DELETED");
        assertThat((boolean) component(result, "reusedExistingTarget")).isTrue();
        assertThat((boolean) component(result, "samePhysicalSourceTarget")).isFalse();
    }

    /** 场景 4a：同一物理文件在执行前被改写，计划 hash 已过时——拒绝登记且新内容字节必须保留。 */
    @Test
    void samePhysicalFileWithChangedSourceIsRejectedWithoutDeletingBytes(@TempDir Path workDir) throws Exception {
        Path target = archivedTarget(workDir);
        Files.createDirectories(target.getParent());
        Files.writeString(target, OLD_BYTES);
        String plannedSha = DigestUtil.computeContentHash(target);
        Files.writeString(target, NEW_BYTES); // 执行前唯一副本被改写

        assertThatThrownBy(() -> invokeTransfer(realLocalAdapter(workDir), workDir,
                LibraryEnums.IngestMode.MOVE, target.toString(), plannedSha))
                .rootCause().hasMessageContaining("hash");

        assertThat(Files.exists(target)).isTrue();
        assertThat(Files.readString(target)).isEqualTo(NEW_BYTES);
        try (var walk = Files.walk(workDir.resolve("target"))) {
            List<Path> all = walk.filter(Files::isRegularFile)
                    .filter(p -> !p.getFileName().toString().startsWith(".umc")).toList();
            assertThat(all).hasSize(1); // 失败清理不留序号孤儿副本
        }
    }

    /** 场景 4b：不同物理文件且来源执行前已变，B2 的 SKIPPED_SOURCE_CHANGED 保护不回退。 */
    @Test
    void differentPhysicalChangedSourceStillSkipsCleanupAndKeepsBothFiles(@TempDir Path workDir) throws Exception {
        Path source = workDir.resolve("source.txt");
        Files.writeString(source, OLD_BYTES);
        Path target = archivedTarget(workDir);
        Files.createDirectories(target.getParent());
        Files.writeString(target, OLD_BYTES);
        String plannedSha = DigestUtil.computeContentHash(source);
        Files.writeString(source, NEW_BYTES);

        Object result = invokeTransfer(realLocalAdapter(workDir), workDir,
                LibraryEnums.IngestMode.MOVE, source.toString(), plannedSha);

        assertThat(Files.readString(source)).isEqualTo(NEW_BYTES);
        assertThat(Files.readString(target)).isEqualTo(OLD_BYTES);
        assertThat((String) component(result, "sourceCleanup")).isEqualTo("SKIPPED_SOURCE_CHANGED");
        assertThat((boolean) component(result, "samePhysicalSourceTarget")).isFalse();
    }

    /** 场景 5：COPY 模式遇到同物理文件同样原地登记，不复制、不清理。 */
    @Test
    void samePhysicalFileInCopyModeRegistersInPlaceWithoutCopy(@TempDir Path workDir) throws Exception {
        Path target = archivedTarget(workDir);
        Files.createDirectories(target.getParent());
        Files.writeString(target, OLD_BYTES);
        String plannedSha = DigestUtil.computeContentHash(target);

        Object result = invokeTransfer(realLocalAdapter(workDir), workDir,
                LibraryEnums.IngestMode.COPY, target.toString(), plannedSha);

        assertThat(Files.exists(target)).isTrue();
        assertThat(Files.readString(target)).isEqualTo(OLD_BYTES);
        assertThat((String) component(result, "sourceCleanup")).isEqualTo("NOT_REQUIRED");
        assertThat((boolean) component(result, "samePhysicalSourceTarget")).isTrue();
    }

    /** 场景 6（受控模拟，非真实云）：远端同节点逻辑别名经 canonicalPath 判定同一对象时零复制零删除。 */
    @Test
    void remoteLogicalAliasIsTreatedAsSameObjectWithoutDeletion(@TempDir Path workDir) throws Exception {
        Path source = archivedTarget(workDir);
        Files.createDirectories(source.getParent());
        Files.writeString(source, OLD_BYTES);
        String plannedSha = DigestUtil.computeContentHash(source);
        final int[] copyCalls = {0};
        final int[] deleteSourceCalls = {0};
        String canonical = "/canonical/work/group/source.txt";
        StorageAdapter remote = (StorageAdapter) Proxy.newProxyInstance(
                StorageAdapter.class.getClassLoader(), new Class<?>[]{StorageAdapter.class},
                (p, m, a) -> switch (m.getName()) {
                    case "supports" -> "WEBDAV";
                    case "canHandle" -> true;
                    case "canonicalPath" -> canonical;
                    case "downloadToSandbox" -> source; // 受控：本地真实字节充当沙箱回读
                    case "copyTo" -> { copyCalls[0]++; yield null; }
                    case "deleteSource" -> { deleteSourceCalls[0]++; yield null; }
                    case "supportsSourceMutation" -> true;
                    case "sourceRevision" -> new StorageAdapter.SourceRevision("rev-1");
                    default -> throw new UnsupportedOperationException(m.getName());
                });

        Object result = invokeTransfer(remote, workDir,
                LibraryEnums.IngestMode.MOVE, source.toString(), plannedSha, "WEBDAV");

        assertThat(copyCalls[0]).isZero();
        assertThat(deleteSourceCalls[0]).isZero();
        assertThat(Files.readString(source)).isEqualTo(OLD_BYTES);
        assertThat((String) component(result, "sourceCleanup")).isEqualTo("NOT_REQUIRED");
        assertThat((boolean) component(result, "samePhysicalSourceTarget")).isTrue();
    }
}
