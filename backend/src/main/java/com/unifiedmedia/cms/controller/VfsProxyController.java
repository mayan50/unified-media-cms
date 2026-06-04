package com.unifiedmedia.cms.controller;

import com.unifiedmedia.cms.pipeline.core.VfsFile;
import com.unifiedmedia.cms.pipeline.core.VfsUriResolver;
import com.unifiedmedia.cms.repository.StorageNodeRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.core.io.FileSystemResource;
import org.springframework.core.io.Resource;
import org.springframework.http.*;
import org.springframework.web.bind.annotation.*;

import java.io.File;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.concurrent.TimeUnit;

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
        headers.setContentType(guessMediaType(vfsUri));
        headers.setCacheControl(
                CacheControl.maxAge(CACHE_MAX_AGE, TimeUnit.SECONDS)
                        .cachePublic().immutable());
        headers.set("Accept-Ranges", "bytes");

        return ResponseEntity.ok()
                .headers(headers)
                .body(resource);
    }

    private MediaType guessMediaType(String vfsUri) {
        String lower = vfsUri.toLowerCase();
        if (lower.endsWith(".jpg") || lower.endsWith(".jpeg")) return MediaType.IMAGE_JPEG;
        if (lower.endsWith(".png")) return MediaType.IMAGE_PNG;
        if (lower.endsWith(".gif")) return MediaType.IMAGE_GIF;
        if (lower.endsWith(".webp")) return MediaType.parseMediaType("image/webp");
        if (lower.endsWith(".pdf")) return MediaType.APPLICATION_PDF;
        if (lower.endsWith(".mp4")) return MediaType.parseMediaType("video/mp4");
        if (lower.endsWith(".mp3")) return MediaType.parseMediaType("audio/mpeg");
        if (lower.endsWith(".srt")) return MediaType.parseMediaType("text/srt");
        if (lower.endsWith(".nfo")) return MediaType.TEXT_PLAIN;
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
                        java.util.Map<String, Object> cfg = node.getConfig();
                        if (cfg != null && cfg.get("basePath") instanceof String bp) return bp;
                        return "/";
                    }).orElse(null);
        } catch (Exception e) {
            return null;
        }
    }
}
