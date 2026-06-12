package com.unifiedmedia.cms.pipeline.executor.strategies;

import com.unifiedmedia.cms.entity.StorageNode;
import com.unifiedmedia.cms.pipeline.core.*;
import com.unifiedmedia.cms.pipeline.storage.StorageAdapterRegistry;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.apache.tika.Tika;
import org.apache.tika.mime.MimeType;
import org.apache.tika.mime.MimeTypes;
import org.springframework.stereotype.Component;

import java.io.InputStream;
import java.util.Locale;
import java.net.URI;
import java.util.Locale;
import java.net.http.HttpClient;
import java.util.Locale;
import java.net.http.HttpRequest;
import java.util.Locale;
import java.net.http.HttpResponse;
import java.util.Locale;
import java.nio.file.Files;
import java.util.Locale;
import java.nio.file.Path;
import java.util.Locale;
import java.time.Duration;
import java.util.Locale;

/**
 * HTTP 搬运策略 — 处理 http:// 和 https:// 协议。
 * <p>
 * 下载网络文件到临时沙盒，通过 Content-Type / Tika 推断真实文件后缀，
 * 修正 relativePath 后上传到目标存储节点。
 * <p>
 * 核心改进：不再依赖 URL 后缀判断文件类型。
 * 像 novelimage.php 这种动态图片接口，URL 路径含 .php 但实际返回 image/jpeg，
 * 现在能正确识别并修正落盘文件名。
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class HttpTransferStrategy implements VfsTransferStrategy {

    private final StorageAdapterRegistry adapterRegistry;

    private static final Tika TIKA = new Tika();
    private static final MimeTypes MIME_TYPES = MimeTypes.getDefaultMimeTypes();

    private final HttpClient httpClient = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(30))
            .followRedirects(HttpClient.Redirect.NORMAL)
            .build();

    @Override
    public boolean supports(String source) {
        return source != null && SourceScheme.from(source) == SourceScheme.HTTP;
    }

    @Override
    public VfsFile transfer(VfsSaveCommand cmd, StorageNode targetNode, String relativePath) {
        StorageAdapter adapter = adapterRegistry.getAdapter(targetNode.getProviderType());

        try {
            // 1. 下载到临时沙盒（保留原始 URL 文件名）
            Path tempFile = downloadToSandbox(cmd.source(), targetNode.getId().toString());

            // 2. 推断真实文件后缀，修正 relativePath
            String detectedExt = detectExtensionFromContent(tempFile);
            String correctedRelativePath = correctRelativePath(relativePath, detectedExt);

            // 3. 上传到目标节点（使用修正后的路径）
            adapter.uploadFromSandbox(targetNode, tempFile, correctedRelativePath);

            // 4. 获取文件大小
            long fileSize = Files.size(tempFile);

            // 5. 清理临时文件
            try { Files.deleteIfExists(tempFile); } catch (Exception ignored) {}

            log.info("[HttpTransferStrategy] Downloaded: {} -> node {} / {}, size={}, detectedExt={}",
                    cmd.source(), targetNode.getName(), correctedRelativePath, fileSize, detectedExt);

            return VfsFileUtils.buildResult(targetNode, correctedRelativePath,
                    VfsFileUtils.extractFileName(correctedRelativePath),
                    guessMimeType(correctedRelativePath),
                    MediaFormat.fromExtension(correctedRelativePath), fileSize);

        } catch (Exception e) {
            throw new RuntimeException("HTTP 下载失败: " + cmd.source(), e);
        }
    }

    // ═══════════════════════════════════════
    //  文件类型推断
    // ═══════════════════════════════════════

    /**
     * 通过文件内容推断真实扩展名。
     * 优先用 Tika 读取文件魔数，最稳。
     */
    private String detectExtensionFromContent(Path file) {
        try {
            String mimeType = TIKA.detect(file);
            MimeType mt = MIME_TYPES.forName(mimeType);
            String ext = mt.getExtension(); // 如 ".jpg"
            if (ext != null && !ext.isEmpty()) {
                // 去掉前导点号，如 ".jpg" -> "jpg"
                return ext.startsWith(".") ? ext.substring(1) : ext;
            }
        } catch (Exception e) {
            log.warn("[HttpTransferStrategy] Tika detection failed, fallback to URL extension: {}", e.getMessage());
        }
        return null;
    }

    /**
     * 修正 relativePath 的后缀。
     * 如果 URL 后缀不是图片格式（如 .php），且推断出了真实后缀（如 jpg），替换之。
     * 如果 URL 后缀本来就是图片格式，且推断结果一致，则不替换。
     */
    private String correctRelativePath(String relativePath, String detectedExt) {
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

    private boolean isImageExtension(String ext) {
        return java.util.Set.of("jpg", "jpeg", "png", "gif", "webp", "bmp", "svg", "tiff", "tif", "avif", "ico")
                .contains(ext);
    }

    // ═══════════════════════════════════════
    //  下载
    // ═══════════════════════════════════════

    private Path downloadToSandbox(String url, String taskId) throws Exception {
        Path sandboxDir = Path.of("/tmp/unified-media-cms/http-cache", taskId);
        Files.createDirectories(sandboxDir);

        String fileName = VfsFileUtils.extractFileName(url);
        if (fileName == null || fileName.isBlank()) {
            fileName = "download_" + System.currentTimeMillis();
        }

        Path targetFile = sandboxDir.resolve(fileName);

        HttpRequest request = HttpRequest.newBuilder()
                .uri(URI.create(url))
                .timeout(Duration.ofMinutes(10))
                .header("User-Agent", "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36")
                .GET()
                .build();

        HttpResponse<InputStream> response = httpClient.send(
                request, HttpResponse.BodyHandlers.ofInputStream());

        if (response.statusCode() >= 400) {
            throw new RuntimeException("HTTP 请求失败: " + response.statusCode());
        }

        try (InputStream is = response.body()) {
            Files.copy(is, targetFile);
        }

        return targetFile;
    }

    private String guessMimeType(String fileName) {
        MediaFormat fmt = MediaFormat.fromExtension(fileName);
        return fmt.getMimeType();
    }
}
