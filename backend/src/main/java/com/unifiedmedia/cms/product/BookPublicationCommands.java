package com.unifiedmedia.cms.product;

import com.unifiedmedia.cms.pipeline.core.*;
import java.util.List;
import java.util.Objects;

/** Resolve runtime sources explicitly; never treat these commands as saved results. */
public final class BookPublicationCommands {
    private BookPublicationCommands() {}

    public static List<VfsSaveCommand> prepare(PublicationPlan plan, ArtifactSourceRegistry sources,
                                               SourceFileAction action) {
        Objects.requireNonNull(plan);
        Objects.requireNonNull(sources);
        Objects.requireNonNull(action);
        return plan.entries().stream().map(entry -> toCommand(plan, entry, sources, action)).toList();
    }

    private static VfsSaveCommand toCommand(PublicationPlan plan,
                                            PublicationPlan.PlannedArtifact artifact,
                                            ArtifactSourceRegistry registry,
                                            SourceFileAction action) {
        String fileName = targetFileName(artifact.targetPath());
        VfsSaveCommand cmd;
        if (registry.contains(artifact.candidateId())) {
            ArtifactSourceRegistry.Source source = registry.resolve(artifact.candidateId());
            if (source instanceof ArtifactSourceRegistry.SandboxSource sandbox) {
                cmd = VfsSaveCommand.fromSandbox(
                        sandbox.sandboxFile(), artifact.mediaCategory(),
                        persistedRole(artifact), targetEntity(artifact), fileName);
            } else if (source instanceof ArtifactSourceRegistry.VfsSource vfs) {
                VfsFile f = vfs.vfsFile();
                cmd = VfsSaveCommand.fromUri(
                        f.getProviderType().toLowerCase(java.util.Locale.ROOT) + "://"
                                + f.getStorageNodeId() + "/" + f.getRemotePath(),
                        artifact.mediaCategory(), persistedRole(artifact), targetEntity(artifact),
                        fileName,
                        persistedRole(artifact) == AssetRole.ORIGINAL_SOURCE ? action : SourceFileAction.NONE);
            } else if (source instanceof ArtifactSourceRegistry.RemoteSource remote) {
                // getReference() 是 RemoteSource 所持的唯一运行时原值；它不会进入计划、
                // decision、DTO 或日志。这里仅交给 HTTP transfer strategy 执行下载。
                cmd = VfsSaveCommand.fromUri(remote.reference().getReference(), artifact.mediaCategory(),
                        persistedRole(artifact), targetEntity(artifact), fileName,
                        persistedRole(artifact) == AssetRole.ORIGINAL_SOURCE ? action : SourceFileAction.NONE);
            } else {
                throw new IllegalStateException("未知来源类型（candidateId=" + artifact.candidateId() + "）");
            }
        } else {
            // PLUGIN-01C.2：未注册来源且非 VFS/沙盒载荷（如 HTTP 封面候选）——
            // 不允许从脱敏展示引用反推完整 URL（那是伪造来源）→ 受控失败。
            // HTTP 候选的真实下载通道由后续阶段接入来源注册表后自然支持。
            throw new AssetPublisher.MissingSourceException(artifact.slotKey());
        }
        return cmd.withProducerNode(artifact.slotKey())
                .withTargetRelativePath(artifact.targetPath());
    }

    private static AssetRole persistedRole(PublicationPlan.PlannedArtifact artifact) {
        return artifact.role().toPersistedRole().orElse(AssetRole.ATTACHMENT);
    }

    private static TargetEntityType targetEntity(PublicationPlan.PlannedArtifact artifact) {
        AssetRole role=persistedRole(artifact);
        return artifact.mainArtifact() || role == AssetRole.ORIGINAL_SOURCE || role == AssetRole.CONVERTED_DOCUMENT
                ? TargetEntityType.ASSET_FILE : TargetEntityType.ASSET_ATTACHMENT;
    }

    private static String targetFileName(String targetPath) {
        int slash = targetPath.lastIndexOf('/');
        return slash < 0 ? targetPath : targetPath.substring(slash + 1);
    }
}
