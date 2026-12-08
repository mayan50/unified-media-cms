package com.unifiedmedia.cms.pipeline.core;

import java.io.File;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;

/**
 * 逐 Task 的候选运行时来源注册表（PLUGIN-01C.2）— Publisher 按 candidateId
 * 解析真实来源的<b>唯一</b>通道，取代未经校验的 {@code Map<String,Object>}。
 * <p>
 * <b>生产契约：</b>
 * <ul>
 *   <li>每个产生 {@link MediaArtifactCandidate} 的节点，在 emit 候选的同时把
 *       candidateId 对应的运行时来源（{@link VfsFile}、沙盒 {@link File} 或受控 HTTP(S) 引用）注册到
 *       Task 上下文的注册表 —— 注册与候选产出在同一节点内发生，Publisher 不猜测；</li>
 *   <li>注册表只存在于单次 Task 执行的内存上下文中，<b>不持久化</b>真实 URL、
 *       临时路径或认证信息；</li>
 *   <li>同一 candidateId 重复注册且来源不同 → 受控失败（禁止静默覆盖）；
 *       相同来源重复注册幂等（恢复重放场景）；</li>
 *   <li>Publisher 查询缺失 candidateId → 受控失败（候选消失，不得冒充/跳过）；</li>
 *   <li>无测试注入通道：生产代码与测试走同一注册入口。</li>
 * </ul>
 * 非线程安全的普通 HashMap 不可用（并行 Task 各自持有独立注册表；单 Task 内
 * 节点串行执行），采用 LinkedHashMap 保证注册顺序稳定。
 */
public final class ArtifactSourceRegistry {

    /** 来源载荷：VfsFile、沙盒 File 或仅 Task 内存生命周期的 HTTP(S) 引用。 */
    public sealed interface Source permits VfsSource, SandboxSource, RemoteSource {
        /** 供发布命令构建的载荷对象（VfsFile 或 File）。 */
        Object payload();
    }

    /** VFS 来源（既有存储对象）。 */
    public record VfsSource(VfsFile vfsFile) implements Source {
        public VfsSource {
            Objects.requireNonNull(vfsFile, "vfsFile 不能为 null");
        }
        @Override public Object payload() { return vfsFile; }
    }

    /** 沙盒来源（本轮 Task 产出/下载的临时文件）。 */
    public record SandboxSource(File sandboxFile) implements Source {
        public SandboxSource {
            Objects.requireNonNull(sandboxFile, "sandboxFile 不能为 null");
        }
        @Override public Object payload() { return sandboxFile; }
    }

    /**
     * 远程下载来源。完整 URL 只保留在该 Task 的内存上下文；本类型的 toString
     * 继承 MediaSourceReference 的脱敏展示，不能用于持久化或日志回显。
     */
    public record RemoteSource(MediaSourceReference reference) implements Source {
        public RemoteSource {
            Objects.requireNonNull(reference, "reference 不能为 null");
            if (reference.getScheme() != MediaSourceReference.Scheme.HTTP
                    && reference.getScheme() != MediaSourceReference.Scheme.HTTPS) {
                throw new IllegalArgumentException("RemoteSource 仅允许 HTTP/HTTPS 来源");
            }
        }
        @Override public Object payload() { return reference; }
        @Override public String toString() { return "RemoteSource{" + reference.toDisplayString() + "}"; }
    }

    private final Map<String, Source> sources = new LinkedHashMap<>();

    /**
     * 注册 candidateId 的运行时来源。
     *
     * @throws ArtifactSourceConflictException candidateId 已注册且来源不同
     */
    public void register(String candidateId, Source source) {
        Objects.requireNonNull(candidateId, "candidateId 不能为 null");
        Objects.requireNonNull(source, "source 不能为 null");
        Source existing = sources.get(candidateId);
        if (existing != null) {
            if (!sameSource(existing, source)) {
                throw new ArtifactSourceConflictException(candidateId);
            }
            return; // 相同来源幂等
        }
        sources.put(candidateId, source);
    }

    /** 便捷注册：VfsFile 来源。 */
    public void registerVfs(String candidateId, VfsFile vfsFile) {
        register(candidateId, new VfsSource(vfsFile));
    }

    /** 便捷注册：沙盒文件来源。 */
    public void registerSandbox(String candidateId, File sandboxFile) {
        register(candidateId, new SandboxSource(sandboxFile));
    }

    /** 便捷注册：HTTP(S) 远程来源。 */
    public void registerRemote(String candidateId, MediaSourceReference reference) {
        register(candidateId, new RemoteSource(reference));
    }

    /**
     * 按 candidateId 解析真实来源（Publisher 唯一查询入口）。
     *
     * @throws ArtifactSourceMissingException 候选未注册（候选消失）
     */
    /** PLUGIN-03C 三.2：是否存在指定前缀的候选（如 "cover" 封面槽位）。 */
    public boolean hasAnyCandidate(String idPrefix) {
        return sources.keySet().stream().anyMatch(k -> k.startsWith(idPrefix));
    }

    public Source resolve(String candidateId) {
        Source source = sources.get(candidateId);
        if (source == null) {
            throw new ArtifactSourceMissingException(candidateId);
        }
        return source;
    }

    /** 是否已注册（测试/诊断用；不暴露内部 Map）。 */
    public boolean contains(String candidateId) {
        return sources.containsKey(candidateId);
    }

    /** 已注册数量（诊断用）。 */
    public int size() {
        return sources.size();
    }

    private static boolean sameSource(Source a, Source b) {
        if (a.getClass() != b.getClass()) return false;
        if (a instanceof VfsSource va && b instanceof VfsSource vb) {
            return va.vfsFile().equals(vb.vfsFile());
        }
        if (a instanceof SandboxSource sa && b instanceof SandboxSource sb) {
            try {
                return sa.sandboxFile().getCanonicalPath()
                        .equals(sb.sandboxFile().getCanonicalPath());
            } catch (Exception e) {
                return sa.sandboxFile().getAbsolutePath()
                        .equals(sb.sandboxFile().getAbsolutePath());
            }
        }
        if (a instanceof RemoteSource ra && b instanceof RemoteSource rb) {
            return ra.reference().equals(rb.reference());
        }
        return false;
    }

    /** candidateId 冲突且来源不同（受控失败，禁止静默覆盖）。 */
    public static final class ArtifactSourceConflictException extends RuntimeException {
        public ArtifactSourceConflictException(String candidateId) {
            super("候选来源注册冲突: " + candidateId + " 已注册且来源不同（禁止静默覆盖）");
        }
    }

    /** candidateId 未注册（候选消失；受控失败，不得冒充/跳过）。 */
    public static final class ArtifactSourceMissingException extends RuntimeException {
        public ArtifactSourceMissingException(String candidateId) {
            super("候选来源缺失: " + candidateId + "（候选可能在重放中消失），不得冒充或跳过");
        }
    }
}
