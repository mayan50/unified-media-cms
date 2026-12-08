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
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * 三轮返工 B2 回归：扫描计划 hash 对应的目标已存在且有效时，该目标属于“复用的既有目标”，
 * 不是本次运行新建的产物——禁止盲目重复制（LOCAL 提交带 REPLACE_EXISTING 语义），
 * 更禁止进入 hash 失败后的无条件清理。失败清理只能处理本次确实拥有的新建副本。
 * <p>
 * 证据分两层：受控模拟 StorageAdapter（代理，全部 IO 动作留痕）验证四个安全场景；
 * 另用生产级真实 LocalStorageAdapter + 真实临时文件验证同一保护在实际处理器上成立。
 * 不接触任何真实网盘或用户原件。A3 的复制前来源 revision 保护必须继续保留。
 */
class ExistingTargetProtectionRegressionTest {

    private static final String OLD_BYTES = "old archived bytes\n";
    private static final String NEW_BYTES = "NEW USER CONTENT NEVER ARCHIVED\n";

    /** 受控模拟适配器：记录每个 IO 动作，copyTo 与实际 LOCAL 提交一样使用 REPLACE_EXISTING。 */
    private static final class Controlled {
        int copyCalls;
        int deleteCalls;
        int deleteSourceCalls;
        final List<String> deletedPaths = new ArrayList<>();
        StorageAdapter proxy;

        StorageAdapter build(Path source, Path targetRoot) {
            proxy = (StorageAdapter) Proxy.newProxyInstance(
                    StorageAdapter.class.getClassLoader(),
                    new Class<?>[]{StorageAdapter.class},
                    (p, method, args) -> switch (method.getName()) {
                        case "supports" -> "LOCAL";
                        case "supportsSourceMutation" -> true;
                        case "sourceRevision" ->
                                new StorageAdapter.SourceRevision(DigestUtil.computeContentHash(source));
                        case "copyTo" -> {
                            copyCalls++;
                            Path target = Path.of((String) args[2]);
                            Files.createDirectories(target.getParent());
                            Files.copy(source, target, java.nio.file.StandardCopyOption.REPLACE_EXISTING);
                            yield null;
                        }
                        case "delete" -> {
                            deleteCalls++;
                            String remote = (String) args[1];
                            deletedPaths.add(remote);
                            Files.deleteIfExists(Path.of(remote));
                            yield null;
                        }
                        case "deleteSource" -> {
                            deleteSourceCalls++;
                            StorageAdapter.SourceRevision expected = (StorageAdapter.SourceRevision) args[2];
                            StorageAdapter.SourceRevision current =
                                    new StorageAdapter.SourceRevision(DigestUtil.computeContentHash(source));
                            if (!current.equals(expected)) throw new IllegalStateException("文件已变化，请重新确认");
                            Files.delete(source);
                            yield null;
                        }
                        default -> throw new UnsupportedOperationException(method.getName());
                    });
            return proxy;
        }
    }

    private Object invokeTransfer(StorageAdapter adapter, Path workDir, String ingestMode,
                                  boolean preCreateTarget, boolean changeSourceBeforeRun) throws Exception {
        Path source = workDir.resolve("source.txt");
        Files.writeString(source, OLD_BYTES);
        String plannedSha = DigestUtil.computeContentHash(source);
        Path target = workDir.resolve("target/work/group/source.txt");
        Files.createDirectories(target.getParent());
        if (preCreateTarget) {
            Files.writeString(target, OLD_BYTES);
        }
        if (changeSourceBeforeRun) {
            Files.writeString(source, NEW_BYTES);
        }
        StorageAdapterRegistry registry = new StorageAdapterRegistry(List.of(adapter));
        Object processor = LibraryScanItemProcessor.class.getConstructors()[0]
                .newInstance(new Object[LibraryScanItemProcessor.class.getConstructors()[0].getParameterCount()]);
        setField(processor, "adapterRegistry", registry);

        StorageNode node = StorageNode.builder()
                .id(UUID.randomUUID()).providerType("LOCAL").name("b2-probe").isReadonly(false).build();
        LibraryScanJob job = LibraryScanJob.builder()
                .ingestMode(ingestMode)
                .targetRoot(workDir.resolve("target").toString())
                .build();
        DiscoveredFile file = new DiscoveredFile("source.txt", source.toString(), "source.txt",
                Files.size(source), plannedSha, "b2-probe");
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

    // ---------------------------------------------------------- 受控模拟适配器（受控模拟，非真实云）

    @Test
    void preExistingTargetWithChangedSourceIsNeitherOverwrittenNorDeleted(@TempDir Path workDir) throws Exception {
        Controlled controlled = new Controlled();
        Path target = archivedTarget(workDir);
        Object result = invokeTransfer(controlled.build(workDir.resolve("source.txt"), workDir.resolve("target")),
                workDir, LibraryEnums.IngestMode.MOVE, true, true);

        // 既有有效目标：零复制、零删除，旧版归档字节原样保留。
        assertThat(controlled.copyCalls).isZero();
        assertThat(controlled.deleteCalls).isZero();
        assertThat(Files.exists(target)).isTrue();
        assertThat(Files.readString(target)).isEqualTo(OLD_BYTES);
        // 来源保留并显式上报“目标已归档／来源未清理”（A3 来源保护不回退）。
        assertThat(Files.readString(workDir.resolve("source.txt"))).isEqualTo(NEW_BYTES);
        assertThat(controlled.deleteSourceCalls).isZero();
        assertThat((String) component(result, "sourceCleanup")).isEqualTo("SKIPPED_SOURCE_CHANGED");
        assertThat((String) component(result, "sourceCleanupReason")).contains("目标已归档").contains("来源未清理");
        assertThat((boolean) component(result, "reusedExistingTarget")).isTrue();
    }

    @Test
    void preExistingValidTargetWithUnchangedSourceIsReusedAndMoveStillCleansSource(@TempDir Path workDir) throws Exception {
        Controlled controlled = new Controlled();
        Path target = archivedTarget(workDir);
        Object result = invokeTransfer(controlled.build(workDir.resolve("source.txt"), workDir.resolve("target")),
                workDir, LibraryEnums.IngestMode.MOVE, true, false);

        assertThat(controlled.copyCalls).isZero();
        assertThat(controlled.deleteCalls).isZero();
        assertThat(Files.readString(target)).isEqualTo(OLD_BYTES);
        assertThat(Files.exists(workDir.resolve("source.txt"))).isFalse();
        assertThat(controlled.deleteSourceCalls).isEqualTo(1);
        assertThat((String) component(result, "sourceCleanup")).isEqualTo("DELETED");
        assertThat((boolean) component(result, "reusedExistingTarget")).isTrue();
    }

    @Test
    void preExistingValidTargetInCopyModeRegistersWithoutTouchingEitherFile(@TempDir Path workDir) throws Exception {
        Controlled controlled = new Controlled();
        Object result = invokeTransfer(controlled.build(workDir.resolve("source.txt"), workDir.resolve("target")),
                workDir, LibraryEnums.IngestMode.COPY, true, false);

        assertThat(controlled.copyCalls).isZero();
        assertThat(Files.readString(archivedTarget(workDir))).isEqualTo(OLD_BYTES);
        assertThat(Files.readString(workDir.resolve("source.txt"))).isEqualTo(OLD_BYTES);
        assertThat((String) component(result, "sourceCleanup")).isEqualTo("NOT_REQUIRED");
        assertThat((boolean) component(result, "reusedExistingTarget")).isTrue();
    }

    @Test
    void newTargetHashFailureCleansOnlyItsOwnArtifactAndLeavesSiblingFilesUntouched(@TempDir Path workDir) throws Exception {
        Controlled controlled = new Controlled();
        Path sibling = workDir.resolve("target/work/group/other.txt");
        Files.createDirectories(sibling.getParent());
        Files.writeString(sibling, "sibling pre-existing bytes");
        String siblingShaBefore = DigestUtil.computeContentHash(sibling);

        assertThatThrownBy(() -> invokeTransfer(
                controlled.build(workDir.resolve("source.txt"), workDir.resolve("target")),
                workDir, LibraryEnums.IngestMode.MOVE, false, true))
                .rootCause().hasMessageContaining("hash");

        // 本次新建的副本被清理；清理目标只可能是自己的路径，兄弟文件逐字节不动。
        assertThat(Files.exists(archivedTarget(workDir))).isFalse();
        assertThat(controlled.deletedPaths).containsExactly(archivedTarget(workDir).toString());
        assertThat(DigestUtil.computeContentHash(sibling)).isEqualTo(siblingShaBefore);
        assertThat(Files.readString(workDir.resolve("source.txt"))).isEqualTo(NEW_BYTES);
        assertThat(controlled.deleteSourceCalls).isZero();
    }

    @Test
    void retryAfterFailureDoesNotProduceDuplicateOrNumberedArtifacts(@TempDir Path workDir) throws Exception {
        Controlled controlled = new Controlled();
        StorageAdapter adapter = controlled.build(workDir.resolve("source.txt"), workDir.resolve("target"));
        // 首次：来源执行前已变，新建目标校验失败并自清理，作业保持可重试。
        assertThatThrownBy(() -> invokeTransfer(adapter, workDir, LibraryEnums.IngestMode.MOVE, false, true))
                .rootCause().hasMessageContaining("hash");
        assertThat(Files.exists(archivedTarget(workDir))).isFalse();

        // 恢复来源为计划版本后重试：正常完成，目标树只有一份归档，无 " (2)" 避让副本。
        Files.writeString(workDir.resolve("source.txt"), OLD_BYTES);
        Object result = invokeTransfer(adapter, workDir, LibraryEnums.IngestMode.MOVE, false, false);
        assertThat((String) component(result, "sourceCleanup")).isEqualTo("DELETED");
        assertThat(Files.readString(archivedTarget(workDir))).isEqualTo(OLD_BYTES);
        try (var walk = Files.walk(workDir.resolve("target"))) {
            List<Path> all = walk.filter(Files::isRegularFile).toList();
            assertThat(all).hasSize(1);
            assertThat(all.get(0).getFileName().toString()).doesNotContain("(2)");
        }
    }

    // ---------------------------------------------------------- 真实 LOCAL 处理器（真实本地 IO）

    private StorageAdapter realLocalAdapter(Path workDir) {
        LocalWriteStagingService staging =
                new LocalWriteStagingService(workDir.resolve("write-ledger").toString());
        return new LocalStorageAdapter(staging);
    }

    @Test
    void realLocalAdapterPreExistingTargetSurvivesChangedSourceMove(@TempDir Path workDir) throws Exception {
        Path target = archivedTarget(workDir);
        // 先落好“扫描前已存在的既有归档目标”再固化基线指纹；invokeTransfer 的 preCreate 只会重写
        // 同内容字节，基线保持有效，断言才能真正证明本次运行没有触碰该目标。
        Files.createDirectories(target.getParent());
        Files.writeString(target, OLD_BYTES);
        Path reference = Files.writeString(workDir.resolve("reference-old.txt"), OLD_BYTES);
        String targetShaBefore = DigestUtil.computeContentHash(target);
        Object result = invokeTransfer(realLocalAdapter(workDir), workDir,
                LibraryEnums.IngestMode.MOVE, true, true);

        // 真实 LOCAL 处理器（提交语义含 REPLACE_EXISTING）下，既有目标的内容与指纹都不得被触碰。
        assertThat(Files.readString(target)).isEqualTo(OLD_BYTES);
        assertThat(DigestUtil.computeContentHash(target)).isEqualTo(targetShaBefore);
        assertThat(DigestUtil.computeContentHash(target)).isEqualTo(DigestUtil.computeContentHash(reference));
        assertThat(Files.readString(workDir.resolve("source.txt"))).isEqualTo(NEW_BYTES);
        assertThat((String) component(result, "sourceCleanup")).isEqualTo("SKIPPED_SOURCE_CHANGED");
        assertThat((boolean) component(result, "reusedExistingTarget")).isTrue();
    }

    @Test
    void realLocalAdapterFreshCopyMoveStillCompletes(@TempDir Path workDir) throws Exception {
        Object result = invokeTransfer(realLocalAdapter(workDir), workDir,
                LibraryEnums.IngestMode.MOVE, false, false);

        assertThat(Files.readString(archivedTarget(workDir))).isEqualTo(OLD_BYTES);
        assertThat(Files.exists(workDir.resolve("source.txt"))).isFalse();
        assertThat((String) component(result, "sourceCleanup")).isEqualTo("DELETED");
        assertThat((boolean) component(result, "reusedExistingTarget")).isFalse();
    }
}
