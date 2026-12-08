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
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * 五轮返工（Standards P1）回归：两个不同的 LOCAL 存储节点记录可以指向同一磁盘位置，
 * 节点行 ID 不同不能证明磁盘上是两份文件。旧实现的 isSamePhysicalFile 在节点 ID 不等时
 * 提前返回 false，跳过 Files.isSameFile，MOVE 随后把与目标同一 inode 的来源删除，唯一副本消失却成功返回。
 * <p>
 * 本类全部使用生产级 {@link LocalStorageAdapter} 与真实临时文件，来源/目标是两个独立 UUID 的
 * LOCAL 节点；断言最终留在磁盘上的有效字节与文件存活，并核对零来源删除，而不只看返回状态。
 * 同节点保护见 {@link SelfTargetMoveProtectionRegressionTest}，本类不重复其场景。
 */
class CrossNodeSelfTargetProtectionRegressionTest {

    private static final String OLD_BYTES = "old archived bytes\n";
    private static final String NEW_BYTES = "NEW USER CONTENT NEVER ARCHIVED\n";

    /** 两个独立节点行（不同 UUID、不同名称），但都是 LOCAL，共用生产级本地适配器。 */
    private Object invokeCrossNode(StorageAdapter adapter, Path workDir, String ingestMode,
                                   String sourceAbsolutePath, String plannedSha) throws Exception {
        StorageAdapterRegistry registry = new StorageAdapterRegistry(List.of(adapter));
        var ctor = LibraryScanItemProcessor.class.getConstructors()[0];
        Object[] args = new Object[ctor.getParameterCount()];
        args[0] = registry;
        Object processor = ctor.newInstance(args);
        setField(processor, "adapterRegistry", registry);

        StorageNode sourceNode = StorageNode.builder()
                .id(UUID.randomUUID()).providerType("LOCAL").name("c5-node-a").isReadonly(false).build();
        StorageNode targetNode = StorageNode.builder()
                .id(UUID.randomUUID()).providerType("LOCAL").name("c5-node-b").isReadonly(false).build();
        assertThat(sourceNode.getId()).isNotEqualTo(targetNode.getId());

        LibraryScanJob job = LibraryScanJob.builder()
                .ingestMode(ingestMode)
                .targetRoot(workDir.resolve("target").toString())
                .build();
        Path source = Path.of(sourceAbsolutePath);
        DiscoveredFile file = new DiscoveredFile("source.txt", sourceAbsolutePath, "source.txt",
                Files.size(source), plannedSha, "c5-node-a");
        Method transferOne = LibraryScanItemProcessor.class.getDeclaredMethod(
                "transferOne", LibraryScanJob.class, Map.class, DiscoveredFile.class,
                StorageNode.class, StorageNode.class);
        transferOne.setAccessible(true);
        return transferOne.invoke(processor, job,
                Map.of("workDisplayName", "work", "groupDisplayName", "group"), file, sourceNode, targetNode);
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

    /** 场景 1：不同 LOCAL 节点、完全相同的绝对路径——同一物理文件必须原地登记，零复制零清理。 */
    @Test
    void differentLocalNodesSameAbsolutePathRegistersInPlaceAndKeepsOnlyCopy(@TempDir Path workDir) throws Exception {
        Path target = archivedTarget(workDir);
        Files.createDirectories(target.getParent());
        Path source = target; // 两个节点行登记同一磁盘位置
        Files.writeString(source, OLD_BYTES);
        String plannedSha = DigestUtil.computeContentHash(source);

        Object result = invokeCrossNode(realLocalAdapter(workDir), workDir,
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

    /** 场景 2a：不同 LOCAL 节点，来源是同一 inode 的硬链接别名，路径字符串不同也不得删除。 */
    @Test
    void differentLocalNodesHardlinkAliasResolvesToSamePhysicalFileAndIsNotDeleted(@TempDir Path workDir) throws Exception {
        Path target = archivedTarget(workDir);
        Files.createDirectories(target.getParent());
        Files.writeString(target, OLD_BYTES);
        String plannedSha = DigestUtil.computeContentHash(target);
        Path hardlinkDir = Files.createDirectories(workDir.resolve("cross-node-hardlink"));
        Path aliasedSource = hardlinkDir.resolve("source.txt");
        Files.createLink(aliasedSource, target);
        assertThat(Files.isSameFile(aliasedSource, target)).isTrue();

        Object result = invokeCrossNode(realLocalAdapter(workDir), workDir,
                LibraryEnums.IngestMode.MOVE, aliasedSource.toString(), plannedSha);

        assertThat(Files.exists(target)).isTrue();
        assertThat(Files.readString(target)).isEqualTo(OLD_BYTES);
        assertThat(Files.exists(aliasedSource)).isTrue();
        assertThat((String) component(result, "sourceCleanup")).isEqualTo("NOT_REQUIRED");
        assertThat((boolean) component(result, "samePhysicalSourceTarget")).isTrue();
    }

    /** 场景 2b：不同 LOCAL 节点，合法符号链接别名经 toRealPath 归一化指向同一真实文件。 */
    @Test
    void differentLocalNodesSymlinkAliasResolvesToSamePhysicalFileAndIsNotDeleted(@TempDir Path workDir) throws Exception {
        Path target = archivedTarget(workDir);
        Files.createDirectories(target.getParent());
        Files.writeString(target, OLD_BYTES);
        String plannedSha = DigestUtil.computeContentHash(target);
        Path aliasLink = Files.createSymbolicLink(workDir.resolve("cross-node-alias-link"), workDir.resolve("target"));
        Path aliasedSource = aliasLink.resolve("work/group/source.txt");
        assertThat(Files.isSameFile(aliasedSource, target)).isTrue();

        Object result = invokeCrossNode(realLocalAdapter(workDir), workDir,
                LibraryEnums.IngestMode.MOVE, aliasedSource.toString(), plannedSha);

        assertThat(Files.exists(target)).isTrue();
        assertThat(Files.readString(target)).isEqualTo(OLD_BYTES);
        assertThat(Files.exists(aliasedSource)).isTrue();
        assertThat((String) component(result, "sourceCleanup")).isEqualTo("NOT_REQUIRED");
        assertThat((boolean) component(result, "samePhysicalSourceTarget")).isTrue();
    }

    /** 场景 3：不同 LOCAL 节点、不同物理文件但内容相同，正常 MOVE 口径不变——复用目标并清理来源。 */
    @Test
    void differentLocalNodesDifferentPhysicalFilesSameContentStillReuseAndMoveCleansSource(@TempDir Path workDir) throws Exception {
        Path source = workDir.resolve("source.txt");
        Files.writeString(source, OLD_BYTES);
        Path target = archivedTarget(workDir);
        Files.createDirectories(target.getParent());
        Files.writeString(target, OLD_BYTES);
        String plannedSha = DigestUtil.computeContentHash(source);
        assertThat(Files.isSameFile(source, target)).isFalse();

        Object result = invokeCrossNode(realLocalAdapter(workDir), workDir,
                LibraryEnums.IngestMode.MOVE, source.toString(), plannedSha);

        assertThat(Files.exists(source)).isFalse();
        assertThat(Files.exists(target)).isTrue();
        assertThat(Files.readString(target)).isEqualTo(OLD_BYTES);
        assertThat((String) component(result, "sourceCleanup")).isEqualTo("DELETED");
        assertThat((boolean) component(result, "reusedExistingTarget")).isTrue();
        assertThat((boolean) component(result, "samePhysicalSourceTarget")).isFalse();
    }

    /** 场景 4：不同 LOCAL 节点、同物理文件、COPY 模式同样原地登记，不复制、不清理。 */
    @Test
    void differentLocalNodesSamePhysicalFileInCopyModeRegistersInPlaceWithoutCopy(@TempDir Path workDir) throws Exception {
        Path target = archivedTarget(workDir);
        Files.createDirectories(target.getParent());
        Files.writeString(target, OLD_BYTES);
        String plannedSha = DigestUtil.computeContentHash(target);

        Object result = invokeCrossNode(realLocalAdapter(workDir), workDir,
                LibraryEnums.IngestMode.COPY, target.toString(), plannedSha);

        assertThat(Files.exists(target)).isTrue();
        assertThat(Files.readString(target)).isEqualTo(OLD_BYTES);
        assertThat((String) component(result, "sourceCleanup")).isEqualTo("NOT_REQUIRED");
        assertThat((boolean) component(result, "samePhysicalSourceTarget")).isTrue();
    }

    /** 场景 5：不同 LOCAL 节点、同物理文件在执行前被改写——hash 拒绝登记且新内容字节保留，无序号孤儿。 */
    @Test
    void differentLocalNodesSamePhysicalFileWithChangedSourceIsRejectedWithoutDeletingBytes(@TempDir Path workDir) throws Exception {
        Path target = archivedTarget(workDir);
        Files.createDirectories(target.getParent());
        Files.writeString(target, OLD_BYTES);
        String plannedSha = DigestUtil.computeContentHash(target);
        Files.writeString(target, NEW_BYTES); // 执行前唯一副本被改写

        assertThatThrownBy(() -> invokeCrossNode(realLocalAdapter(workDir), workDir,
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
}
