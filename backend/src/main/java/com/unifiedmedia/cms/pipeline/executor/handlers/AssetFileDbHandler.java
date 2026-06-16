package com.unifiedmedia.cms.pipeline.executor.handlers;

import com.unifiedmedia.cms.entity.AssetFile;
import com.unifiedmedia.cms.entity.StorageNode;
import com.unifiedmedia.cms.pipeline.core.*;
import com.unifiedmedia.cms.repository.AssetFileRepository;
import com.unifiedmedia.cms.repository.StorageNodeRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;

/**
 * 主文件数据库写库策略 — 写入 asset_files 表。
 * <p>
 * 拦截条件：{@link TargetEntityType#ASSET_FILE}
 * <p>
 * 去重逻辑：同资产 + 同 mediaFormat 的文件只保留一条记录，重跑时更新而非新增。
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class AssetFileDbHandler implements VfsDbHandler {

    private final AssetFileRepository assetFileRepository;
    private final StorageNodeRepository storageNodeRepository;

    @Override
    public boolean supports(TargetEntityType targetEntity) {
        return targetEntity == TargetEntityType.ASSET_FILE;
    }

    @Override
    public void saveRecord(VfsSaveCommand cmd, VfsFile savedPhysicalFile, TaskContext context) {
        String mediaFormat = resolveMediaFormat(cmd, savedPhysicalFile);
        String mimeType = savedPhysicalFile.getMimeType() != null
                ? savedPhysicalFile.getMimeType() : "application/octet-stream";

        // 去重：同资产同格式 → 更新，否则新增
        AssetFile entity = assetFileRepository.findByAssetId(context.getAssetId())
                .stream()
                .filter(f -> mediaFormat.equals(f.getMediaFormat()))
                .findFirst()
                .map(existing -> updateExisting(existing, savedPhysicalFile, cmd, mimeType, mediaFormat))
                .orElseGet(() -> createNew(context, savedPhysicalFile, cmd, mimeType, mediaFormat));

        // 写入内容指纹
        entity.setContentHash(savedPhysicalFile.getContentHash());

        // 渐进补算：如果 contentHash 仍为空但本地文件可访问，尝试计算
        if (entity.getContentHash() == null && savedPhysicalFile.getLocalPath() != null
                && !savedPhysicalFile.getLocalPath().isBlank()) {
            try {
                String hash = DigestUtil.computeContentHash(
                        java.nio.file.Path.of(savedPhysicalFile.getLocalPath()));
                entity.setContentHash(hash);
                log.debug("[AssetFileDbHandler] Backfilled content hash for asset={}, format={}",
                        context.getAssetId(), mediaFormat);
            } catch (Exception e) {
                log.warn("[AssetFileDbHandler] Failed to backfill content hash: {}", e.getMessage());
            }
        }

        assetFileRepository.save(entity);

        log.info("[AssetFileDbHandler] Saved AssetFile: assetId={}, role={}, path={}, format={}, hash={}",
                context.getAssetId(), cmd.targetRole(), entity.getRemotePath(), mediaFormat,
                entity.getContentHash() != null ? entity.getContentHash().substring(0, 8) + "…" : "null");
    }

    private AssetFile updateExisting(AssetFile existing, VfsFile savedPhysicalFile,
                                      VfsSaveCommand cmd, String mimeType, String mediaFormat) {
        existing.setStorageNodeId(savedPhysicalFile.getStorageNodeId());
        existing.setRemotePath(savedPhysicalFile.getRemotePath());
        existing.setFileName(savedPhysicalFile.getFileName() != null
                ? savedPhysicalFile.getFileName() : cmd.originalFileName());
        existing.setFileSize(savedPhysicalFile.getSize());
        existing.setMimeType(mimeType);
        existing.setMediaCategory(cmd.mediaCategory().name());
        existing.setMediaFormat(mediaFormat);
        existing.setMediaDetails(buildMediaDetails(cmd));
        log.debug("[AssetFileDbHandler] Updating existing AssetFile id={}", existing.getId());
        return existing;
    }

    private AssetFile createNew(TaskContext context, VfsFile savedPhysicalFile,
                                 VfsSaveCommand cmd, String mimeType, String mediaFormat) {
        return AssetFile.builder()
                .assetId(context.getAssetId())
                .storageNodeId(savedPhysicalFile.getStorageNodeId())
                .remotePath(savedPhysicalFile.getRemotePath())
                .fileName(savedPhysicalFile.getFileName() != null ? savedPhysicalFile.getFileName() : cmd.originalFileName())
                .fileSize(savedPhysicalFile.getSize())
                .mimeType(mimeType)
                .mediaCategory(cmd.mediaCategory().name())
                .mediaFormat(mediaFormat)
                .mediaDetails(buildMediaDetails(cmd))
                .build();
    }

    /**
     * 从 Command 的 targetRole 或文件扩展名推断 mediaFormat。
     */
    private String resolveMediaFormat(VfsSaveCommand cmd, VfsFile savedPhysicalFile) {
        // 优先从文件信息中获取
        if (savedPhysicalFile.getFormat() != null && savedPhysicalFile.getFormat() != MediaFormat.UNKNOWN) {
            return savedPhysicalFile.getFormat().getExtension();
        }
        // 从 originalFileName 扩展名推断
        if (cmd.originalFileName() != null && cmd.originalFileName().contains(".")) {
            String ext = cmd.originalFileName()
                    .substring(cmd.originalFileName().lastIndexOf('.') + 1).toUpperCase(Locale.ROOT);
            MediaFormat fmt = MediaFormat.fromExtension(ext);
            if (fmt != MediaFormat.UNKNOWN) return fmt.getExtension();
        }
        // 从 remotePath 扩展名推断（最后兜底）
        if (savedPhysicalFile.getRemotePath() != null && savedPhysicalFile.getRemotePath().contains(".")) {
            String ext = savedPhysicalFile.getRemotePath()
                    .substring(savedPhysicalFile.getRemotePath().lastIndexOf('.') + 1).toUpperCase(Locale.ROOT);
            MediaFormat fmt = MediaFormat.fromExtension(ext);
            if (fmt != MediaFormat.UNKNOWN) return fmt.getExtension();
        }
        // 特定角色的默认值
        return switch (cmd.targetRole()) {
            case EPUB_CONVERTED -> "EPUB";
            default -> cmd.targetRole().name();
        };
    }

    /**
     * 构建 mediaDetails JSONB 字段。
     * <p>
     * 从 source URI 中提取源存储节点信息（sourceNodeName + sourceNodeType），
     * 供前端展示"来源"：如 ORIGINAL_SOURCE 角色文件来自哪个 WebDAV 节点。
     */
    private Map<String, Object> buildMediaDetails(VfsSaveCommand cmd) {
        Map<String, Object> details = new HashMap<>();
        details.put("assetRole", cmd.targetRole().name());
        details.put("source", cmd.source());

        // 从 source URI 中提取源节点信息
        // 格式: webdav://{nodeId}/path 或 local://{nodeId}/path
        String source = cmd.source();
        if (source != null) {
            try {
                // 提取协议后的第一个路径段作为节点 ID
                String scheme = source.contains("://") ? source.substring(0, source.indexOf("://")) : "";
                if (!scheme.isEmpty()) {
                    String pathPart = source.substring(source.indexOf("://") + 3);
                    String nodeIdStr = pathPart.contains("/") ? pathPart.substring(0, pathPart.indexOf("/")) : pathPart;
                    UUID sourceNodeId = UUID.fromString(nodeIdStr);
                    StorageNode sourceNode = storageNodeRepository.findById(sourceNodeId).orElse(null);
                    if (sourceNode != null) {
                        details.put("sourceNodeName", sourceNode.getName());
                        details.put("sourceNodeType", sourceNode.getProviderType());
                    }
                }
            } catch (Exception e) {
                // source 不是合法的 VFS URI（可能是沙盒路径），忽略
                log.debug("[AssetFileDbHandler] Cannot extract source node from: {}", source);
            }
        }
        return details;
    }
}
