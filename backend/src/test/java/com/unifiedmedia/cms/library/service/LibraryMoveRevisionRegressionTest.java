package com.unifiedmedia.cms.library.service;

import com.unifiedmedia.cms.entity.StorageNode;
import com.unifiedmedia.cms.library.model.LibraryEnums;
import com.unifiedmedia.cms.library.service.CollectionGroupingHeuristic.DiscoveredFile;
import com.unifiedmedia.cms.pipeline.core.DigestUtil;
import com.unifiedmedia.cms.pipeline.core.StorageAdapter;
import com.unifiedmedia.cms.pipeline.storage.StorageAdapterRegistry;
import com.unifiedmedia.cms.entity.LibraryScanJob;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * 二轮返工 A3 回归：MOVE 删除依据必须与实际归档的那一版来源绑定。
 * 使用真实处理器（反射调用 transferOne）＋真实临时文件＋受控模拟 StorageAdapter（代理），
 * 不接触任何真实网盘；复制前/复制中/校验后/删除瞬间四个变化窗口分别复现。
 * 旧实现复制后才取 revision，会把归档期间出现的新内容当作已归档版本删掉。
 */
class LibraryMoveRevisionRegressionTest {

    private static final String OLD_BYTES = "old archived bytes\n";
    private static final String NEW_BYTES = "NEW USER CONTENT NEVER ARCHIVED\n";

    private enum Scenario { UNCHANGED, MID_COPY, POST_VERIFY, PRE_COPY, DELETE_REJECTS_AFTER_CHANGE, POLICY_REJECTION }

    /** 受控模拟适配器：revision 身份＝当前字节 sha，内容一变身份必然变；所有动作留痕。 */
    private final class ControlledAdapter {
        Scenario scenario;
        int revisionCalls;
        int deleteInvocations;
        StorageAdapter.SourceRevision expectedAtDelete;
        StorageAdapter proxy;

        StorageAdapter build(Path source, Path targetRoot) {
            proxy = (StorageAdapter) Proxy.newProxyInstance(
                    StorageAdapter.class.getClassLoader(),
                    new Class<?>[]{StorageAdapter.class},
                    (p, method, args) -> switch (method.getName()) {
                        case "supports" -> "LOCAL";
                        case "supportsSourceMutation" -> true;
                        case "sourceRevision" -> {
                            revisionCalls++;
                            if (scenario == Scenario.POST_VERIFY && revisionCalls == 2) {
                                Files.writeString(source, NEW_BYTES);
                            }
                            yield new StorageAdapter.SourceRevision(DigestUtil.computeContentHash(source));
                        }
                        case "copyTo" -> {
                            Path target = Path.of((String) args[2]);
                            Files.createDirectories(target.getParent());
                            Files.copy(source, target);
                            if (scenario == Scenario.MID_COPY) {
                                Files.writeString(source, NEW_BYTES);
                            }
                            yield null;
                        }
                        case "delete" -> {
                            Files.deleteIfExists(Path.of((String) args[1]));
                            yield null;
                        }
                        case "deleteSource" -> {
                            deleteInvocations++;
                            expectedAtDelete = (StorageAdapter.SourceRevision) args[2];
                            if (scenario == Scenario.DELETE_REJECTS_AFTER_CHANGE) {
                                // 模拟“校验通过→删除”窗口内来源被替换：适配器拒绝按旧身份删除。
                                Files.writeString(source, NEW_BYTES);
                            }
                            StorageAdapter.SourceRevision current =
                                    new StorageAdapter.SourceRevision(DigestUtil.computeContentHash(source));
                            if (!current.equals(expectedAtDelete) || scenario == Scenario.POLICY_REJECTION) {
                                throw new IllegalStateException(
                                        scenario == Scenario.POLICY_REJECTION
                                                ? "存储节点只读或正在维护，不能修改文件"
                                                : "文件已变化，请重新确认");
                            }
                            Files.delete(source);
                            yield null;
                        }
                        default -> throw new UnsupportedOperationException(method.getName());
                    });
            return proxy;
        }
    }

    private Object invokeTransfer(Path workDir, ControlledAdapter controlled, Scenario scenario) throws Exception {
        Path source = workDir.resolve("source.txt");
        Files.writeString(source, OLD_BYTES);
        String plannedSha = DigestUtil.computeContentHash(source);
        if (scenario == Scenario.PRE_COPY) {
            Files.writeString(source, NEW_BYTES);
        }
        controlled.scenario = scenario;
        StorageAdapter adapter = controlled.build(source, workDir.resolve("target"));
        StorageAdapterRegistry registry = new StorageAdapterRegistry(java.util.List.of(adapter));
        Object processor = LibraryScanItemProcessor.class.getConstructors()[0]
                .newInstance(new Object[LibraryScanItemProcessor.class.getConstructors()[0].getParameterCount()]);
        setField(processor, "adapterRegistry", registry);

        StorageNode node = StorageNode.builder()
                .id(UUID.randomUUID()).providerType("LOCAL").name("controlled-probe").build();
        LibraryScanJob job = LibraryScanJob.builder()
                .ingestMode(LibraryEnums.IngestMode.MOVE)
                .targetRoot(workDir.resolve("target").toString())
                .build();
        DiscoveredFile file = new DiscoveredFile("source.txt", source.toString(), "source.txt",
                Files.size(workDir.resolve("source.txt")), plannedSha, "controlled-probe");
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

    @Test
    void unchangedMoveDeletesArchivedRevisionAndReportsCleanup(@TempDir Path workDir) throws Exception {
        ControlledAdapter controlled = new ControlledAdapter();
        Object result = invokeTransfer(workDir, controlled, Scenario.UNCHANGED);
        Path source = workDir.resolve("source.txt");
        assertThat(Files.exists(source)).isFalse();
        assertThat(Files.readString(archivedTarget(workDir))).isEqualTo(OLD_BYTES);
        assertThat(controlled.deleteInvocations).isEqualTo(1);
        assertThat(component(result, "sourceCleanup")).isEqualTo("DELETED");
    }

    @Test
    void sourceChangedDuringCopyRetainsNewSourceAndReportsArchivedNotCleaned(@TempDir Path workDir) throws Exception {
        ControlledAdapter controlled = new ControlledAdapter();
        Object result = invokeTransfer(workDir, controlled, Scenario.MID_COPY);
        Path source = workDir.resolve("source.txt");
        // 新内容从未归档，绝不能被 MOVE 删除。
        assertThat(Files.exists(source)).isTrue();
        assertThat(Files.readString(source)).isEqualTo(NEW_BYTES);
        // 旧版本已安全归档，作业不算失败。
        assertThat(Files.readString(archivedTarget(workDir))).isEqualTo(OLD_BYTES);
        assertThat(controlled.deleteInvocations).isZero();
        assertThat((String) component(result, "sourceCleanup")).isEqualTo("SKIPPED_SOURCE_CHANGED");
        assertThat((String) component(result, "sourceCleanupReason"))
                .contains("目标已归档").contains("来源未清理");
    }

    @Test
    void sourceChangedAfterVerifyRetainsSourceAndReportsArchivedNotCleaned(@TempDir Path workDir) throws Exception {
        ControlledAdapter controlled = new ControlledAdapter();
        Object result = invokeTransfer(workDir, controlled, Scenario.POST_VERIFY);
        Path source = workDir.resolve("source.txt");
        assertThat(Files.exists(source)).isTrue();
        assertThat(Files.readString(source)).isEqualTo(NEW_BYTES);
        assertThat(Files.readString(archivedTarget(workDir))).isEqualTo(OLD_BYTES);
        assertThat(controlled.deleteInvocations).isZero();
        assertThat((String) component(result, "sourceCleanup")).isEqualTo("SKIPPED_SOURCE_CHANGED");
        assertThat((String) component(result, "sourceCleanupReason"))
                .contains("目标已归档").contains("来源未清理");
    }

    @Test
    void sourceChangedBeforeCopyAbortsArchivingAndNeverCallsDelete(@TempDir Path workDir) throws Exception {
        ControlledAdapter controlled = new ControlledAdapter();
        Path source = workDir.resolve("source.txt");
        assertThatThrownBy(() -> invokeTransfer(workDir, controlled, Scenario.PRE_COPY))
                .rootCause().hasMessageContaining("hash");
        // 归档前已变化：没有任何删除动作，新来源原样保留。
        assertThat(Files.exists(source)).isTrue();
        assertThat(Files.readString(source)).isEqualTo(NEW_BYTES);
        assertThat(controlled.deleteInvocations).isZero();
        assertThat(Files.exists(archivedTarget(workDir))).isFalse();
    }

    @Test
    void deleteRejectedAfterLastMileChangeRetainsNewSourceAndDoesNotFailArchiving(@TempDir Path workDir) throws Exception {
        ControlledAdapter controlled = new ControlledAdapter();
        Object result = invokeTransfer(workDir, controlled, Scenario.DELETE_REJECTS_AFTER_CHANGE);
        Path source = workDir.resolve("source.txt");
        assertThat(Files.exists(source)).isTrue();
        assertThat(Files.readString(source)).isEqualTo(NEW_BYTES);
        assertThat(Files.readString(archivedTarget(workDir))).isEqualTo(OLD_BYTES);
        assertThat(controlled.deleteInvocations).isEqualTo(1);
        // 删除窗口内身份变化：归档照样成功，清理状态显式上报而不是整项失败。
        assertThat((String) component(result, "sourceCleanup")).isEqualTo("SKIPPED_SOURCE_CHANGED");
        assertThat((String) component(result, "sourceCleanupReason"))
                .contains("目标已归档").contains("来源未清理");
    }

    @Test
    void policyRejectionWithUnchangedSourceStillFailsAndStaysRetryable(@TempDir Path workDir) {
        ControlledAdapter controlled = new ControlledAdapter();
        // 身份始终未变、仅策略/权限拒绝（等价只读节点）：MOVE 语义未完成，维持 FAILED 可重试契约，
        // 不得把“请求的来源清理未执行”包装成成功。
        assertThatThrownBy(() -> invokeTransfer(workDir, controlled, Scenario.POLICY_REJECTION))
                .cause().hasMessageContaining("来源清理未完成");
        Path source = workDir.resolve("source.txt");
        assertThat(Files.exists(source)).isTrue();
        assertThat(controlled.deleteInvocations).isEqualTo(1);
    }
}
