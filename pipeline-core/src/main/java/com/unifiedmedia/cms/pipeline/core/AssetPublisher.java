package com.unifiedmedia.cms.pipeline.core;

import java.util.Objects;

/**
 * 资产发布器（PLUGIN-01C.2）— 受控失败类型与命令形态的唯一归属。
 * <p>
 * PLUGIN-01C.2 修正：plan → 命令的转换已移入
 * {@code AssetPublisherNode}（按 Task 运行时 {@link ArtifactSourceRegistry}
 * 按 candidateId 解析真实来源）；本类不再提供可被旁路使用的
 * {@code Map<String, ResolvedSource>} 转换入口。保留：
 * <ul>
 *   <li>{@link MissingSourceException} — 候选消失的受控失败类型；</li>
 *   <li>{@link ResolvedSource} — 来源载荷的领域表达（VfsFile 或沙盒 File）。</li>
 * </ul>
 */
public final class AssetPublisher {

    private AssetPublisher() {
    }

    /**
     * 发布期真实来源（由 Task 运行时注册表解析；pipeline-core 不读取文件系统）。
     *
     * @param candidateId 候选 ID（与计划条目来源对应）
     * @param sandboxFile 沙盒文件（重放候选生产阶段产出；可空）
     * @param vfsFile     VFS 对象（主文件场景；可空）
     */
    public record ResolvedSource(String candidateId, java.io.File sandboxFile, VfsFile vfsFile) {
        public ResolvedSource {
            Objects.requireNonNull(candidateId, "candidateId 不能为 null");
            if (sandboxFile == null && vfsFile == null) {
                throw new IllegalArgumentException("候选 " + candidateId + " 无真实来源（既无沙盒文件也无 VFS 对象）");
            }
        }
    }

    /** 候选消失异常（受控；消息不含原始引用）。 */
    public static final class MissingSourceException extends RuntimeException {
        public MissingSourceException(String slotKey) {
            super("发布失败：槽位 " + slotKey + " 的候选来源缺失（候选可能在重放中消失），不得冒充或跳过");
        }
    }
}
