package com.unifiedmedia.cms.pipeline.executor.strategies;

import com.unifiedmedia.cms.entity.StorageNode;
import com.unifiedmedia.cms.pipeline.core.*;
import com.unifiedmedia.cms.pipeline.storage.StorageAdapterRegistry;
import com.unifiedmedia.cms.repository.StorageNodeRepository;
import com.unifiedmedia.cms.service.VfsUriResolverImpl;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.UUID;

/**
 * VFS URI 搬运策略 — 处理 local://、minio://、s3:// 等协议。
 * <p>
 * 同节点：根据 {@link SourceFileAction} 选择 NONE/COPY/MOVE/HARDLINK/SYMLINK。<br>
 * 跨节点：下载源文件 → 上传到目标节点 → 清理临时文件。
 * <p>
 * <b>sourceFileAction 作用范围：</b>仅当命令角色为 ORIGINAL_SOURCE 且同节点时生效。
 * 其他角色（EPUB_CONVERTED、COVER 等）的同节点操作始终为 MOVE。
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class VfsUriTransferStrategy implements VfsTransferStrategy {

    private final VfsUriResolverImpl uriResolver;
    private final StorageAdapterRegistry adapterRegistry;
    private final StorageNodeRepository storageNodeRepository;

    @Override
    public boolean supports(String source) {
        return source != null && SourceScheme.from(source) == SourceScheme.VFS;
    }

    @Override
    public VfsFile transfer(VfsSaveCommand cmd, StorageNode targetNode, String relativePath) {
        VfsFile sourceFile = uriResolver.resolve(cmd.source());
        if (sourceFile == null) {
            throw new IllegalArgumentException("无法解析 VFS URI: " + cmd.source());
        }

        UUID sourceNodeId = sourceFile.getStorageNodeId();
        UUID targetNodeId = targetNode.getId();

        if (sourceNodeId.equals(targetNodeId)) {
            return sameNodeTransfer(sourceFile, targetNode, relativePath, cmd);
        } else {
            return crossNodeTransfer(sourceFile, targetNode, relativePath);
        }
    }

    // ═══════════════════════════════════════
    //  同节点传输
    // ═══════════════════════════════════════

    /**
     * 同节点传输 — 根据 sourceFileAction 选择操作方式。
     * <p>
     * sourceFileAction 仅对 ORIGINAL_SOURCE 角色生效。
     * 其他角色（EPUB、COVER 等）始终使用 MOVE（即 adapter.rename）。
     */
    private VfsFile sameNodeTransfer(VfsFile sourceFile, StorageNode node,
                                      String relativePath, VfsSaveCommand cmd) {
        // 判断是否使用 sourceFileAction — 仅 ORIGINAL_SOURCE 角色生效
        boolean isSourceFile = cmd.targetRole() == AssetRole.ORIGINAL_SOURCE;
        SourceFileAction action = isSourceFile
                ? (cmd.sourceFileAction() != null ? cmd.sourceFileAction() : SourceFileAction.NONE)
                : SourceFileAction.MOVE;

        StorageAdapter adapter = adapterRegistry.getAdapter(node.getProviderType());
        String oldPath = sourceFile.getRemotePath();

        switch (action) {
            case NONE -> {
                // 不执行任何文件操作，数据库记录指向源文件原始路径
                log.info("[VfsUriTransfer] SourceFileAction=NONE, no file operation. DB record points to: {}", oldPath);
                Path sourceAbsPath = VfsFileUtils.resolveAbsolutePath(node, oldPath);
                return VfsFile.builder()
                        .storageNodeId(node.getId())
                        .providerType(node.getProviderType())
                        .remotePath(oldPath)
                        .localPath(sourceFile.getLocalPath() != null ? sourceFile.getLocalPath() : sourceAbsPath.toString())
                        .fileName(sourceFile.getFileName())
                        .mimeType(sourceFile.getMimeType())
                        .format(sourceFile.getFormat())
                        .size(sourceFile.getSize())
                        .build();
            }
            case COPY -> {
                adapter.copyTo(node, oldPath, relativePath);
                log.info("[VfsUriTransfer] SourceFileAction=COPY: {} -> {}", oldPath, relativePath);
            }
            case MOVE -> {
                adapter.rename(node, oldPath, relativePath);
                log.info("[VfsUriTransfer] SourceFileAction=MOVE: {} -> {}", oldPath, relativePath);
            }
            case HARDLINK -> {
                adapter.hardlink(node, oldPath, relativePath);
                log.info("[VfsUriTransfer] SourceFileAction=HARDLINK: {} -> {}", oldPath, relativePath);
            }
            case SYMLINK -> {
                adapter.symlink(node, oldPath, relativePath);
                log.info("[VfsUriTransfer] SourceFileAction=SYMLINK: {} -> {}", oldPath, relativePath);
            }
        }

        return VfsFileUtils.buildResult(node, relativePath,
                VfsFileUtils.extractFileName(relativePath),
                sourceFile.getMimeType(), sourceFile.getFormat(), sourceFile.getSize());
    }

    // ═══════════════════════════════════════
    //  跨节点传输
    // ═══════════════════════════════════════

    /**
     * 跨节点传输：下载源文件 → 上传到目标节点 → 清理临时文件。
     * <p>
     * 安全性：只清理沙盒目录下的临时文件，不删用户源文件。
     */
    private VfsFile crossNodeTransfer(VfsFile sourceFile, StorageNode targetNode, String relativePath) {
        StorageAdapter sourceAdapter = adapterRegistry.getAdapter(sourceFile.getProviderType());
        StorageAdapter targetAdapter = adapterRegistry.getAdapter(targetNode.getProviderType());

        StorageNode sourceNode = findSourceNode(sourceFile.getStorageNodeId());

        // 1. 下载到临时沙盒
        Path tempFile = sourceAdapter.downloadToSandbox(sourceNode, sourceFile, "cross-node-transfer");

        // 2. 上传到目标节点
        targetAdapter.uploadFromSandbox(targetNode, tempFile, relativePath);

        // 3. 安全清理临时文件
        VfsFileUtils.cleanupSandboxFile(tempFile);

        log.info("[VfsUriTransfer] Cross-node: {} -> node {} / {}",
                sourceFile.getRemotePath(), targetNode.getName(), relativePath);

        return VfsFileUtils.buildResult(targetNode, relativePath,
                VfsFileUtils.extractFileName(relativePath),
                sourceFile.getMimeType(), sourceFile.getFormat(), sourceFile.getSize());
    }

    // ═══════════════════════════════════════
    //  辅助方法
    // ═══════════════════════════════════════

    private StorageNode findSourceNode(UUID nodeId) {
        return storageNodeRepository.findById(nodeId)
                .orElseThrow(() -> new IllegalStateException("源存储节点不存在: " + nodeId));
    }
}
