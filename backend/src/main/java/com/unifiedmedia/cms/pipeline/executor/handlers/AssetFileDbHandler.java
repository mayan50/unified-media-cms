package com.unifiedmedia.cms.pipeline.executor.handlers;

import com.unifiedmedia.cms.entity.AssetFile;
import com.unifiedmedia.cms.entity.StorageNode;
import com.unifiedmedia.cms.pipeline.core.*;
import com.unifiedmedia.cms.pipeline.executor.*;
import com.unifiedmedia.cms.repository.AssetFileRepository;
import com.unifiedmedia.cms.repository.AssetRepository;
import com.unifiedmedia.cms.repository.AssetContentVersionRepository;
import com.unifiedmedia.cms.repository.StorageNodeRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;

/**
 * 主文件数据库写库策略 — 写入 asset_files 表。
 * <p>
 * 拦截条件：{@link TargetEntityType#ASSET_FILE}
 * <p>
 * 同作品、同地址、同用途的派生文件复用记录；不同地址仍独立关联。
 * 此处只关联已由发布边界校验的物理文件，不授权覆盖现存文件或推断内容版本。
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class AssetFileDbHandler implements PublicationRecordWriter {

    private final AssetFileRepository assetFileRepository;
    private final StorageNodeRepository storageNodeRepository;
    private final AssetRepository assetRepository;
    private final AssetContentVersionRepository contentVersions;
    private final com.unifiedmedia.cms.content.BookConversionRefreshQueue conversionRefresh;

    @Override
    @Transactional
    public void savePublication(VfsSaveCommand cmd, VfsFile savedPhysicalFile, PublicationOwner context) {
        String mediaFormat = resolveMediaFormat(cmd, savedPhysicalFile);
        String mimeType = savedPhysicalFile.getMimeType() != null
                ? savedPhysicalFile.getMimeType() : "application/octet-stream";

        AssetFile entity = association(context, savedPhysicalFile, cmd, mimeType, mediaFormat);

        // 写入内容指纹
        entity.setContentHash(savedPhysicalFile.getContentHash());
        entity.setPublicationState("VALID");
        if (isConversion(cmd)) {
            String inputHash=context.conversionInputHash();
            if (inputHash!=null && inputHash.matches("[0-9a-f]{64}"))
                entity.getMediaDetails().put(com.unifiedmedia.cms.content.ConversionInputIdentity.KEY,inputHash);
        }

        // 渐进补算：如果 contentHash 仍为空但本地文件可访问，尝试计算
        if (entity.getContentHash() == null && savedPhysicalFile.getLocalPath() != null
                && !savedPhysicalFile.getLocalPath().isBlank()) {
            try {
                String hash = DigestUtil.computeContentHash(
                        java.nio.file.Path.of(savedPhysicalFile.getLocalPath()));
                entity.setContentHash(hash);
                log.debug("[AssetFileDbHandler] Backfilled content hash for asset={}, format={}",
                        context.assetId(), mediaFormat);
            } catch (Exception e) {
                log.warn("[AssetFileDbHandler] Failed to backfill content hash");
            }
        }

        assetFileRepository.save(entity);
        if(isConversion(cmd) && entity.getContentVersionId()!=null)
            conversionRefresh.published(entity.getContentVersionId());

        log.info("[AssetFileDbHandler] Saved AssetFile: role={}, format={}", cmd.targetRole(), mediaFormat);
    }

    private AssetFile association(PublicationOwner context, VfsFile file, VfsSaveCommand cmd,
                                  String mime, String format) {
        if (cmd.targetRole() != AssetRole.EPUB_CONVERTED && cmd.targetRole() != AssetRole.CONVERTED_DOCUMENT)
            return createNew(context, file, cmd, mime, format);
        if (file.getContentHash() == null || !file.getContentHash().matches("[0-9a-f]{64}"))
            throw new IllegalStateException("输出文件内容身份不可验证");
        assetRepository.lockContentOwner(context.assetId())
                .orElseThrow(() -> new IllegalStateException("作品不存在"));
        UUID versionId = contentVersion(context);
        if (versionId != null && contentVersions.findById(versionId)
                .filter(version -> context.assetId().equals(version.getAssetId())).isEmpty())
            throw new IllegalStateException("生成文件的正文版本归属无效");
        var existing = assetFileRepository.findAllByRemotePathAndStorageNodeId(file.getRemotePath(), file.getStorageNodeId());
        if (existing.isEmpty()) return createNew(context, file, cmd, mime, format);
        // Never pick an arbitrary row, collapse different purposes, or reinterpret a version/body file.
        if (existing.size() != 1) throw new IllegalStateException("输出文件关联不唯一");
        AssetFile current = existing.get(0);
        if (!context.assetId().equals(current.getAssetId()) || current.getMediaDetails() == null
                || !cmd.targetRole().name().equals(current.getMediaDetails().get("assetRole"))
                || !java.util.Objects.equals(current.getContentVersionId(), versionId)
                || !java.util.Objects.equals(current.getPublicationPurpose(), versionId == null ? null : "CONVERSION"))
            throw new IllegalStateException("输出文件归属或用途不一致");
        current.setFileName(file.getFileName() != null ? file.getFileName() : cmd.originalFileName());
        current.setFileSize(file.getSize());
        current.setMimeType(mime);
        current.setMediaCategory(cmd.mediaCategory().name());
        current.setMediaFormat(format);
        current.setMediaDetails(buildMediaDetails(cmd));
        return current;
    }

    private AssetFile createNew(PublicationOwner context, VfsFile savedPhysicalFile,
                                 VfsSaveCommand cmd, String mimeType, String mediaFormat) {
        return AssetFile.builder()
                .assetId(context.assetId())
                .contentVersionId(isConversion(cmd) ? contentVersion(context) : null)
                .publicationPurpose(isConversion(cmd) && contentVersion(context) != null ? "CONVERSION" : null)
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

    private static boolean isConversion(VfsSaveCommand command) {
        return command.targetRole() == AssetRole.EPUB_CONVERTED || command.targetRole() == AssetRole.CONVERTED_DOCUMENT;
    }

    private static UUID contentVersion(PublicationOwner context) {
        return context.versionId();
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
        // 不持久化远程 URL query/token 或本机沙盒绝对路径；执行期原值只在 Command 生命周期内。
        details.put("source", cmd.safeSourceDescription());

        // 产出节点名（如 "FormatConverterNode"），用于重产出时定位节点
        if (cmd.producerNode() != null) {
            details.put("producerNode", cmd.producerNode());
        }

        // 从 source URI 中提取源节点信息
        // 格式: webdav://{nodeId}/path 或 local://{nodeId}/path
        String source = cmd.source();
        if (cmd.scheme() == SourceScheme.VFS && source != null) {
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
                log.debug("[AssetFileDbHandler] Cannot extract source node from {}", cmd.safeSourceDescription());
            }
        }
        return details;
    }
}
