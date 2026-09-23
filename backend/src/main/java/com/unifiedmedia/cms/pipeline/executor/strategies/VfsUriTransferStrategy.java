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
 * VFS URI 搬运策略 — 处理 local://、minio://、s3://、webdav:// 等协议。
 * <p>
 * 同节点：根据 {@link SourceFileAction} 选择 NONE/COPY/MOVE/HARDLINK/SYMLINK。<br>
 * 跨节点：
 * <ul>
 *   <li>NONE — 不做物理传输，DB 记录指向源节点</li>
 *   <li>COPY — 下载源文件 → 上传目标节点，源文件保留</li>
 *   <li>MOVE — 下载源文件 → 上传目标节点 → 删除源文件</li>
 * </ul>
 * <p>
 * <b>sourceFileAction 作用范围：</b>仅对 ORIGINAL_SOURCE 角色生效。
 * 其他角色（EPUB_CONVERTED、COVER 等）始终为 MOVE 语义。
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

        // ── sourceFileAction=NONE 且跨节点：不做物理传输，DB 记录指向源节点 ──
        if (!sourceNodeId.equals(targetNodeId) && isSourceFileNone(cmd)) {
            log.info("[VfsUriTransfer] SourceFileAction=NONE, cross-node: skip transfer. " +
                     "DB record points to source node {} / {}", sourceNodeId, sourceFile.getRemotePath());
            StorageNode sourceNode = findSourceNode(sourceNodeId);

            // 获取文件大小：如果 sourceFile 没有 size，通过 adapter 下载获取
            Long fileSize = sourceFile.getSize();
            if (fileSize == null || fileSize <= 0) {
                fileSize = probeFileSize(sourceNode, sourceFile);
            }

            return VfsFile.builder()
                    .storageNodeId(sourceNodeId)
                    .providerType(sourceFile.getProviderType())
                    .remotePath(sourceFile.getRemotePath())
                    .localPath(sourceFile.getLocalPath())
                    .fileName(sourceFile.getFileName())
                    .mimeType(sourceFile.getMimeType())
                    .format(sourceFile.getFormat())
                    .size(fileSize)
                    .build();
        }

        if (sourceNodeId.equals(targetNodeId)) {
            return sameNodeTransfer(sourceFile, targetNode, relativePath, cmd);
        } else {
            return crossNodeTransfer(sourceFile, targetNode, relativePath, cmd);
        }
    }

    /**
     * 判断是否为 ORIGINAL_SOURCE + sourceFileAction=NONE 的场景。
     * 仅对原始源文件生效，EPUB/COVER 等产出物不受影响。
     */
    private boolean isSourceFileNone(VfsSaveCommand cmd) {
        if (cmd.targetRole() != AssetRole.ORIGINAL_SOURCE) return false;
        SourceFileAction action = cmd.sourceFileAction() != null ? cmd.sourceFileAction() : SourceFileAction.NONE;
        return action == SourceFileAction.NONE;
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
     * 如果 sourceFileAction=MOVE 且角色为 ORIGINAL_SOURCE，传输后删除源节点上的文件。
     * 其他情况（COPY/非源文件角色）保留源文件。
     * <p>
     * 安全性：只清理沙盒目录下的临时文件；源文件删除仅在 MOVE 模式下执行。
     */
    private VfsFile crossNodeTransfer(VfsFile sourceFile, StorageNode targetNode,
                                       String relativePath, VfsSaveCommand cmd) {
        StorageAdapter sourceAdapter = adapterRegistry.getAdapter(sourceFile.getProviderType());
        StorageAdapter targetAdapter = adapterRegistry.getAdapter(targetNode.getProviderType());

        StorageNode sourceNode = findSourceNode(sourceFile.getStorageNodeId());

        // 1. 下载到临时沙盒
        Path tempFile = sourceAdapter.downloadToSandbox(sourceNode, sourceFile, "cross-node-transfer");

        // 2. 获取文件大小（从已下载的临时文件，比源 VfsFile 更可靠）
        long fileSize;
        try {
            fileSize = Files.size(tempFile);
        } catch (Exception e) {
            log.warn("[VfsUriTransfer] Cannot determine file size from temp file: {}", tempFile, e);
            fileSize = sourceFile.getSize() != null ? sourceFile.getSize() : 0L;
        }

        // 3. 上传到目标节点
        targetAdapter.uploadFromSandbox(targetNode, tempFile, relativePath);

        // 4. 安全清理临时文件
        VfsFileUtils.cleanupSandboxFile(tempFile);

        // 5. 如果是 MOVE 模式 + ORIGINAL_SOURCE 角色，删除源节点上的文件
        if (cmd.targetRole() == AssetRole.ORIGINAL_SOURCE && cmd.sourceFileAction() == SourceFileAction.MOVE) {
            try {
                sourceAdapter.delete(sourceNode, sourceFile.getRemotePath());
                log.info("[VfsUriTransfer] SourceFileAction=MOVE, deleted source file: node={} / {}",
                        sourceNode.getName(), sourceFile.getRemotePath());
            } catch (Exception e) {
                log.warn("[VfsUriTransfer] Failed to delete source file after MOVE: node={} / {}",
                        sourceNode.getName(), sourceFile.getRemotePath(), e);
            }
        }

        log.info("[VfsUriTransfer] Cross-node: {} -> node {} / {}, size={}, action={}",
                sourceFile.getRemotePath(), targetNode.getName(), relativePath, fileSize,
                cmd.sourceFileAction());

        return VfsFileUtils.buildResult(targetNode, relativePath,
                VfsFileUtils.extractFileName(relativePath),
                sourceFile.getMimeType(), sourceFile.getFormat(), fileSize);
    }

    // ═══════════════════════════════════════
    //  辅助方法
    // ═══════════════════════════════════════

    private StorageNode findSourceNode(UUID nodeId) {
        return storageNodeRepository.findById(nodeId)
                .orElseThrow(() -> new IllegalStateException("源存储节点不存在: " + nodeId));
    }

    /**
     * 探测远程文件大小：下载到沙盒获取大小后立即删除。
     * <p>
     * 仅在 sourceFileAction=NONE 模式下使用，因为此时不传输文件但 DB 需要记录 fileSize。
     */
    private Long probeFileSize(StorageNode sourceNode, VfsFile sourceFile) {
        try {
            StorageAdapter adapter = adapterRegistry.getAdapter(sourceNode.getProviderType());
            Path tempFile = adapter.downloadToSandbox(sourceNode, sourceFile, "probe-size");
            long size = Files.size(tempFile);
            VfsFileUtils.cleanupSandboxFile(tempFile);
            log.debug("[VfsUriTransfer] Probed file size: node={}, path={}, size={}",
                    sourceNode.getName(), sourceFile.getRemotePath(), size);
            return size;
        } catch (Exception e) {
            log.warn("[VfsUriTransfer] Failed to probe file size: node={}, path={}",
                    sourceNode.getName(), sourceFile.getRemotePath(), e);
            return null;
        }
    }
}
