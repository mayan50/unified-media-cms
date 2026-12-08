package com.unifiedmedia.cms.pipeline.executor.strategies;

import com.unifiedmedia.cms.pipeline.core.StorageConnection;
import com.unifiedmedia.cms.pipeline.core.*;
import com.unifiedmedia.cms.pipeline.fetch.RemoteArtifactDownloader;
import com.unifiedmedia.cms.pipeline.fetch.RemoteFetchException;
import com.unifiedmedia.cms.pipeline.storage.StorageAdapterRegistry;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.apache.tika.Tika;
import org.apache.tika.mime.MimeType;
import org.apache.tika.mime.MimeTypes;
import org.springframework.stereotype.Component;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Locale;

/**
 * HTTP 搬运策略 — 处理 http:// 和 https:// 协议（REMOTE-01 收口后）。
 * <p>
 * 本策略只负责"下载结果 → StorageAdapter"的衔接；URI/主机/IP/重定向/大小/超时/
 * 临时文件生命周期全部集中在 {@link RemoteArtifactDownloader}（唯一下载边界，
 * 每一跳经 {@link com.unifiedmedia.cms.pipeline.fetch.RemoteArtifactFetchPolicy} 校验）。
 * <p>
 * 下载成功后仍用 Tika 按内容推断真实后缀，修正 relativePath（旧命令兼容行为；
 * 显式 PublicationPlan 路径保持权威不被改写）。临时文件在成功/失败所有路径下
 * 由下载器或本策略 finally 删除。
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class HttpTransferStrategy implements VfsTransferStrategy {

    private final StorageAdapterRegistry adapterRegistry;
    private final RemoteArtifactDownloader downloader;

    private static final Tika TIKA = new Tika();
    private static final MimeTypes MIME_TYPES = MimeTypes.getDefaultMimeTypes();

    @Override
    public boolean supports(String source) {
        return source != null && SourceScheme.from(source) == SourceScheme.HTTP;
    }

    @Override
    public VfsFile transfer(VfsSaveCommand cmd, StorageConnection targetNode, String relativePath) {
        StorageAdapter adapter = adapterRegistry.getAdapter(targetNode.getProviderType());
        Path tempFile = null;
        try {
            // 1. 受控下载（SSRF 校验 + 手工重定向 + 大小上限 + 随机临时文件名）
            RemoteArtifactDownloader.DownloadedArtifact artifact = downloader.download(cmd.source());
            tempFile = artifact.tempFile();
            String contentHash = com.unifiedmedia.cms.pipeline.core.DigestUtil.computeContentHash(tempFile);
            if (contentHash == null) throw new IllegalStateException("下载产物内容身份不可验证");

            // 2. 推断真实文件后缀，修正 relativePath
            String detectedExt = detectExtensionFromContent(tempFile);
            // 显式 PublicationPlan 路径是发布闭环唯一权威，不能因内容推断悄悄改写。
            // 旧命令仍保持历史的格式修正兼容行为。
            String correctedRelativePath = cmd.targetRelativePath() != null
                    ? relativePath : correctRelativePath(relativePath, detectedExt);

            // 3. 上传到目标节点（使用修正后的路径）
            String displayName=VfsFileUtils.extractFileName(correctedRelativePath);
            correctedRelativePath=adapter.publishFromSandbox(targetNode, tempFile, correctedRelativePath);

            // 4. 获取文件大小
            long fileSize = Files.size(tempFile);

            log.info("[HttpTransferStrategy] Downloaded: {} -> node {} / {}, size={}, detectedExt={}",
                    cmd.safeSourceDescription(), targetNode.getName(), correctedRelativePath, fileSize, detectedExt);

            VfsFile result = VfsFileUtils.buildResult(targetNode, correctedRelativePath,
                    displayName,
                    guessMimeType(displayName),
                    MediaFormat.fromExtension(displayName), fileSize);
            result.setContentHash(contentHash);
            return result;

        } catch (RemoteFetchException e) {
            // 稳定错误码 + 脱敏 detail（不含原 URL/query/本机路径/底层 message）
            throw new RuntimeException("HTTP 下载失败 [" + e.codeName() + "]: " + e.getMessage());
        } catch (Exception e) {
            // 上传等其他失败：不把底层异常链带出去（可能含完整 URL 或本机临时路径）
            throw new RuntimeException("HTTP 搬运失败: " + cmd.safeSourceDescription()
                    + "（" + e.getClass().getSimpleName() + "）");
        } finally {
            // 成功与失败路径统一清理：只删本次下载器返回的临时文件
            if (tempFile != null) {
                downloader.deleteTempFile(tempFile);
            }
        }
    }

    // ═══════════════════════════════════════
    //  文件类型推断
    // ═══════════════════════════════════════

    /**
     * 通过文件内容推断真实扩展名。
     * 优先用 Tika 读取文件魔数，最稳。
     */
    private static String detectExtensionFromContent(Path file) {
        try {
            String mimeType = TIKA.detect(file);
            MimeType mt = MIME_TYPES.forName(mimeType);
            String ext = mt.getExtension(); // 如 ".jpg"
            if (ext != null && !ext.isEmpty()) {
                // 去掉前导点号，如 ".jpg" -> "jpg"
                return ext.startsWith(".") ? ext.substring(1) : ext;
            }
        } catch (Exception e) {
            // Tika 的 message 可能包含本机临时绝对路径，只记录异常类型。
            log.warn("[HttpTransferStrategy] Tika detection failed, fallback to URL extension: {}",
                    e.getClass().getSimpleName());
        }
        return null;
    }

    /**
     * 修正 relativePath 的后缀。
     * 如果 URL 后缀不是图片格式（如 .php），且推断出了真实后缀（如 jpg），替换之。
     * 如果 URL 后缀本来就是图片格式，且推断结果一致，则不替换。
     */
    private static String correctRelativePath(String relativePath, String detectedExt) {
        if (detectedExt == null || detectedExt.isBlank()) return relativePath;

        int dotIdx = relativePath.lastIndexOf('.');
        if (dotIdx < 0) {
            // 无后缀，追加推断的后缀
            return relativePath + "." + detectedExt;
        }

        String currentExt = relativePath.substring(dotIdx + 1).toLowerCase(Locale.ROOT);

        // 当前后缀是已知图片格式且与推断一致 — 不替换
        if (isImageExtension(currentExt) && currentExt.equals(detectedExt.toLowerCase(Locale.ROOT))) {
            return relativePath;
        }

        // 当前后缀不是图片格式（如 php, asp, do）或与推断不一致 — 替换
        log.info("[HttpTransferStrategy] Correcting extension: {} -> {} (was {}, detected {})",
                relativePath, relativePath.substring(0, dotIdx + 1) + detectedExt,
                currentExt, detectedExt);
        return relativePath.substring(0, dotIdx + 1) + detectedExt;
    }

    private static boolean isImageExtension(String ext) {
        return java.util.Set.of("jpg", "jpeg", "png", "gif", "webp", "bmp", "svg", "tiff", "tif", "avif", "ico")
                .contains(ext);
    }

    private String guessMimeType(String fileName) {
        MediaFormat fmt = MediaFormat.fromExtension(fileName);
        return fmt.getMimeType();
    }

    /** Preserve the existing MIME correction contract without uploading in the preparation step. */
    public static String preparedTargetPath(VfsSaveCommand command, String address, Path bytes) {
        return command.targetRelativePath() != null ? address
                : correctRelativePath(address, detectExtensionFromContent(bytes));
    }
}
