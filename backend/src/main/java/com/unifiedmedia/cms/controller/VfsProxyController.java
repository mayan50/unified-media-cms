package com.unifiedmedia.cms.controller;

import com.unifiedmedia.cms.pipeline.core.VfsFile;
import com.unifiedmedia.cms.pipeline.core.VfsUriResolver;
import com.unifiedmedia.cms.repository.StorageNodeRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.apache.tika.Tika;
import org.springframework.core.io.FileSystemResource;
import org.springframework.core.io.Resource;
import org.springframework.http.*;
import org.springframework.web.bind.annotation.*;

import java.io.File;
import java.util.Locale;
import java.io.InputStream;
import java.util.Locale;
import java.net.URLDecoder;
import java.util.Locale;
import java.nio.charset.StandardCharsets;
import java.util.Locale;
import java.nio.file.Files;
import java.util.Locale;
import java.nio.file.Path;
import java.util.Locale;
import java.util.concurrent.TimeUnit;
import java.util.Locale;

/**
 * VFS 文件流代理接口。
 *
 * GET /api/vfs/proxy?uri=local://{nodeId}/{path}
 *
 * - 注入 HTTP 强缓存头（Cache-Control: public, max-age=604800, immutable）
 * - Spring MVC 自动支持 Http Range（配置 spring.web.resources.add-mappings=true）
 */
@Slf4j
@RestController
@RequestMapping("/api/vfs")
@RequiredArgsConstructor
public class VfsProxyController {

    private static final long CACHE_MAX_AGE = 604800L; // 7 days
    private static final Tika TIKA = new Tika();

    private final VfsUriResolver vfsUriResolver;
    private final StorageNodeRepository storageNodeRepository;

    /**
     * 代理文件流。
     * 接收内部 VFS URI，解析为物理文件，返回给前端。
     */
    @GetMapping("/proxy")
    public ResponseEntity<Resource> proxyFile(
            @RequestParam(value = "uri", required = false) String encodedUri) {

        if (encodedUri == null || encodedUri.isBlank()) {
            return ResponseEntity.badRequest().build();
        }

        String vfsUri = URLDecoder.decode(encodedUri, StandardCharsets.UTF_8);
        log.debug("[VfsProxy] Proxying: {}", vfsUri);

        VfsFile vfsFile = vfsUriResolver.resolve(vfsUri);
        if (vfsFile == null) {
            log.warn("[VfsProxy] Cannot resolve VFS URI: {}", vfsUri);
            return ResponseEntity.notFound().build();
        }

        // Resolve physical file from VfsFile
        String localPath = vfsFile.getLocalPath();
        if (localPath == null || localPath.isEmpty()) {
            log.warn("[VfsProxy] No local path for VFS URI: {}", vfsUri);
            return ResponseEntity.notFound().build();
        }

        File file = new File(localPath);

        // 路径遍历防护：确保解析后的文件路径在节点 basePath 内
        String basePath = vfsFile.getStorageNodeId() != null
                ? resolveBasePathForNode(vfsFile.getStorageNodeId()) : null;
        if (basePath != null) {
            String canonicalFile;
            String canonicalBase;
            try {
                canonicalFile = file.getCanonicalPath();
                canonicalBase = new File(basePath).getCanonicalPath();
                if (!canonicalFile.startsWith(canonicalBase)) {
                    log.warn("[VfsProxy] Path traversal attempt blocked: {} is outside base {}", localPath, basePath);
                    return ResponseEntity.status(HttpStatus.FORBIDDEN).build();
                }
            } catch (java.io.IOException e) {
                log.warn("[VfsProxy] Failed to canonicalize path: {}", localPath);
                return ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR).build();
            }
        }

        if (!file.exists()) {
            log.warn("[VfsProxy] File not found on disk: {}", localPath);
            return ResponseEntity.notFound().build();
        }

        Resource resource = new FileSystemResource(file);

        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(detectMediaType(file, vfsUri));
        headers.setCacheControl(
                CacheControl.maxAge(CACHE_MAX_AGE, TimeUnit.SECONDS)
                        .cachePublic().immutable());
        headers.set("Accept-Ranges", "bytes");

        return ResponseEntity.ok()
                .headers(headers)
                .body(resource);
    }

    /**
     * 检测文件的真实 MIME 类型。
     * <p>
     * 策略：先按 URL 后缀快速匹配，如果后缀不认识（如 .php/.asp/.do 等动态图片接口），
     * 则用 Apache Tika 读取文件头部魔数推断真实类型。
     * <p>
     * 这解决了晋江 novelimage.php 等动态图片接口返回 octet-stream 导致浏览器无法渲染的问题。
     */
    private MediaType detectMediaType(File file, String vfsUri) {
        // 第一步：按 URL 后缀快速匹配（零开销）
        MediaType byExtension = guessMediaTypeByExtension(vfsUri);
        if (byExtension != MediaType.APPLICATION_OCTET_STREAM) {
            return byExtension;
        }

        // 第二步：后缀不认识，用 Tika 探测文件内容
        try {
            String detected = TIKA.detect(file);
            MediaType mediaType = MediaType.parseMediaType(detected);
            log.debug("[VfsProxy] Tika detected {} for file with unknown extension: {}", detected, file.getName());
            return mediaType;
        } catch (Exception e) {
            log.warn("[VfsProxy] Tika detection failed, fallback to octet-stream for: {}", file.getName());
            return MediaType.APPLICATION_OCTET_STREAM;
        }
    }

    /**
     * 按 URL 后缀猜测 MIME 类型（快速路径）。
     */
    private MediaType guessMediaTypeByExtension(String vfsUri) {
        String lower = vfsUri.toLowerCase(Locale.ROOT);
        if (lower.endsWith(".jpg") || lower.endsWith(".jpeg")) return MediaType.IMAGE_JPEG;
        if (lower.endsWith(".png")) return MediaType.IMAGE_PNG;
        if (lower.endsWith(".gif")) return MediaType.IMAGE_GIF;
        if (lower.endsWith(".webp")) return MediaType.parseMediaType("image/webp");
        if (lower.endsWith(".bmp")) return MediaType.parseMediaType("image/bmp");
        if (lower.endsWith(".svg")) return MediaType.parseMediaType("image/svg+xml");
        if (lower.endsWith(".avif")) return MediaType.parseMediaType("image/avif");
        if (lower.endsWith(".ico")) return MediaType.parseMediaType("image/x-icon");
        if (lower.endsWith(".tiff") || lower.endsWith(".tif")) return MediaType.parseMediaType("image/tiff");
        if (lower.endsWith(".pdf")) return MediaType.APPLICATION_PDF;
        if (lower.endsWith(".mp4")) return MediaType.parseMediaType("video/mp4");
        if (lower.endsWith(".mkv")) return MediaType.parseMediaType("video/x-matroska");
        if (lower.endsWith(".webm")) return MediaType.parseMediaType("video/webm");
        if (lower.endsWith(".mp3")) return MediaType.parseMediaType("audio/mpeg");
        if (lower.endsWith(".flac")) return MediaType.parseMediaType("audio/flac");
        if (lower.endsWith(".ogg") || lower.endsWith(".oga")) return MediaType.parseMediaType("audio/ogg");
        if (lower.endsWith(".srt")) return MediaType.parseMediaType("text/srt");
        if (lower.endsWith(".nfo")) return MediaType.TEXT_PLAIN;
        if (lower.endsWith(".xml")) return MediaType.APPLICATION_XML;
        if (lower.endsWith(".json")) return MediaType.APPLICATION_JSON;
        if (lower.endsWith(".zip")) return MediaType.parseMediaType("application/zip");
        return MediaType.APPLICATION_OCTET_STREAM;
    }

    /**
     * 根据存储节点 ID 解析 basePath，用于路径遍历防护。
     */
    private String resolveBasePathForNode(java.util.UUID nodeId) {
        try {
            return storageNodeRepository.findById(nodeId)
                    .map(node -> {
                        if (node.getBasePath() != null && !node.getBasePath().isBlank()) return node.getBasePath();
                        return "/";
                    }).orElse(null);
        } catch (Exception e) {
            return null;
        }
    }
}
