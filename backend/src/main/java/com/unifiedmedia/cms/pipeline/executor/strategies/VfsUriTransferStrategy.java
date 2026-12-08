package com.unifiedmedia.cms.pipeline.executor.strategies;

import com.unifiedmedia.cms.pipeline.core.StorageConnection;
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
 *   <li>原文件 MOVE 由 SourceMovePublication 协调，策略不得提前删除来源</li>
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
    private final com.unifiedmedia.cms.pipeline.spi.TemporaryFileService temporaryFiles;

    @Override
    public boolean supports(String source) {
        return source != null && SourceScheme.from(source) == SourceScheme.VFS;
    }

    @Override
    public VfsFile transfer(VfsSaveCommand cmd, StorageConnection targetNode, String relativePath) {
        VfsFile sourceFile = uriResolver.resolve(cmd.source());
        if (sourceFile == null) {
            throw new IllegalArgumentException("无法解析 VFS URI: " + cmd.safeSourceDescription());
        }

        UUID sourceNodeId = sourceFile.getStorageNodeId();
        UUID targetNodeId = targetNode.getId();

        // ── sourceFileAction=NONE 且跨节点：不做物理传输，DB 记录指向源节点 ──
        if (!sourceNodeId.equals(targetNodeId) && isSourceFileNone(cmd)) {
            log.info("[VfsUriTransfer] SourceFileAction=NONE, cross-node: skip transfer. " +
                     "DB record points to source node {} / {}", sourceNodeId, sourceFile.getRemotePath());
            StorageConnection sourceNode = findSourceNode(sourceNodeId);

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

        StorageConnection sourceNode = findSourceNode(sourceNodeId);
        if (cmd.sourceFileAction() == SourceFileAction.MOVE && (Boolean.TRUE.equals(sourceNode.getIsReadonly())
                || Boolean.TRUE.equals(sourceNode.getIsMaintaining()))) throw new IllegalStateException("源连接只读或正在维护，不能移动");
        // LOCAL 节点不再代表文件夹。不同节点也在同一宿主文件系统上；走本地原语，
        // 包括 same-file 保护，避免 COPY→DELETE 把同一个实际文件误删。
        if (!sourceNodeId.equals(targetNodeId) && "LOCAL".equals(sourceNode.getProviderType()) && "LOCAL".equals(targetNode.getProviderType())) {
            return sameNodeTransfer(sourceFile, targetNode, relativePath, cmd);
        }
        if (sourceNodeId.equals(targetNodeId) || sameRemoteConnection(sourceNode, targetNode)) {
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
    private VfsFile sameNodeTransfer(VfsFile sourceFile, StorageConnection node,
                                      String relativePath, VfsSaveCommand cmd) {
        // 判断是否使用 sourceFileAction — 仅 ORIGINAL_SOURCE 角色生效
        boolean isSourceFile = cmd.targetRole() == AssetRole.ORIGINAL_SOURCE;
        SourceFileAction action = isSourceFile
                ? (cmd.sourceFileAction() != null ? cmd.sourceFileAction() : SourceFileAction.NONE)
                : SourceFileAction.MOVE;

        StorageAdapter adapter = adapterRegistry.getAdapter(node.getProviderType());
        String oldPath = sourceFile.getRemotePath();
        if (action != SourceFileAction.NONE &&
                com.unifiedmedia.cms.pipeline.storage.StoragePaths.resource(node, oldPath).equals(
                        com.unifiedmedia.cms.pipeline.storage.StoragePaths.resource(node, relativePath))) {
            if (!adapter.exists(node, oldPath)) throw new IllegalStateException("源文件不存在，不能完成文件整理");
            return VfsFileUtils.buildResult(node, oldPath, sourceFile.getFileName(),
                    sourceFile.getMimeType(), sourceFile.getFormat(), sourceFile.getSize());
        }

        switch (action) {
            case NONE -> {
                // 不执行任何文件操作，数据库记录指向源文件原始路径
                log.info("[VfsUriTransfer] SourceFileAction=NONE, no file operation. DB record points to: {}", oldPath);
                String sourceLocalPath = VfsFileUtils.resolveLocalPath(node, oldPath);
                return VfsFile.builder()
                        .storageNodeId(node.getId())
                        .providerType(node.getProviderType())
                        .remotePath(oldPath)
                        .localPath(sourceLocalPath)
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
                if (isSourceFile) throw new IllegalStateException("原文件移动必须通过已提交的发布边界执行");
                adapter.rename(node, oldPath, relativePath);
                log.info("[VfsUriTransfer] SourceFileAction=MOVE: {} -> {}", oldPath, relativePath);
            }
            case HARDLINK -> {
                try { adapter.hardlink(node, oldPath, relativePath); }
                catch (UnsupportedOperationException e) { adapter.copyTo(node, oldPath, relativePath); }
                log.info("[VfsUriTransfer] SourceFileAction=HARDLINK: {} -> {}", oldPath, relativePath);
            }
            case SYMLINK -> {
                try { adapter.symlink(node, oldPath, relativePath); }
                catch (UnsupportedOperationException e) { adapter.copyTo(node, oldPath, relativePath); }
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
     * 原文件 MOVE 必须走发布提交边界；本方法只传输并保留源文件。
     * <p>
     * 安全性：只清理沙盒目录下的临时文件；源文件删除仅在 MOVE 模式下执行。
     */
    private VfsFile crossNodeTransfer(VfsFile sourceFile, StorageConnection targetNode,
                                       String relativePath, VfsSaveCommand cmd) {
        StorageAdapter sourceAdapter = adapterRegistry.getAdapter(sourceFile.getProviderType());
        StorageAdapter targetAdapter = adapterRegistry.getAdapter(targetNode.getProviderType());

        StorageConnection sourceNode = findSourceNode(sourceFile.getStorageNodeId());

        if (cmd.targetRole()==AssetRole.ORIGINAL_SOURCE && cmd.sourceFileAction()==SourceFileAction.MOVE)
            throw new IllegalStateException("原文件移动必须通过已提交的发布边界执行");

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

        String displayName=VfsFileUtils.extractFileName(relativePath);
        // 3. 上传结束（含失败）释放登记副本；本地原文件未知于临时服务，不会误删。
        try {
            relativePath=targetAdapter.publishFromSandbox(targetNode, tempFile, relativePath);
        } finally {
            var cleanup = temporaryFiles.releaseFile(tempFile);
            if (!cleanup.complete()) log.warn("[VfsUriTransfer] 临时副本清理失败，保留登记待重试");
        }

        // Original MOVE is coordinated outside this transfer-only boundary, after DB commit.

        log.info("[VfsUriTransfer] Cross-node: {} -> node {} / {}, size={}, action={}",
                sourceFile.getRemotePath(), targetNode.getName(), relativePath, fileSize,
                cmd.sourceFileAction());

        return VfsFileUtils.buildResult(targetNode, relativePath,
                displayName,
                sourceFile.getMimeType(), sourceFile.getFormat(), fileSize);
    }

    // ═══════════════════════════════════════
    //  辅助方法
    // ═══════════════════════════════════════

    private StorageConnection findSourceNode(UUID nodeId) {
        return storageNodeRepository.findById(nodeId)
                .orElseThrow(() -> new IllegalStateException("源存储节点不存在: " + nodeId));
    }

    private static boolean sameRemoteConnection(StorageConnection source, StorageConnection target) {
        if (!java.util.Objects.equals(source.getProviderType(), target.getProviderType())) return false;
        var a = source.getConfig();
        var b = target.getConfig();
        return switch (source.getProviderType()) {
            case "WEBDAV" -> a.get("url") != null && java.util.Objects.equals(a.get("url"), b.get("url"));
            case "S3", "MINIO" -> a.get("bucket") != null && java.util.Objects.equals(a.get("bucket"), b.get("bucket"))
                    && java.util.Objects.equals(a.get("endpoint"), b.get("endpoint"))
                    && java.util.Objects.equals(a.get("region"), b.get("region"));
            default -> false;
        };
    }

    /**
     * 探测远程文件大小：下载到沙盒获取大小后立即删除。
     * <p>
     * 仅在 sourceFileAction=NONE 模式下使用，因为此时不传输文件但 DB 需要记录 fileSize。
     */
    private Long probeFileSize(StorageConnection sourceNode, VfsFile sourceFile) {
        Path tempFile = null;
        try {
            StorageAdapter adapter = adapterRegistry.getAdapter(sourceNode.getProviderType());
            tempFile = adapter.downloadToSandbox(sourceNode, sourceFile, "probe-size");
            long size = Files.size(tempFile);
            log.debug("[VfsUriTransfer] Probed file size: node={}, path={}, size={}",
                    sourceNode.getName(), sourceFile.getRemotePath(), size);
            return size;
        } catch (Exception e) {
            log.warn("[VfsUriTransfer] Failed to probe file size: node={}, path={}",
                    sourceNode.getName(), sourceFile.getRemotePath(), e);
            return null;
        } finally {
            temporaryFiles.releaseFile(tempFile);
        }
    }
}
