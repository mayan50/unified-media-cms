package com.unifiedmedia.cms.controller;

import com.unifiedmedia.cms.entity.StorageNode;
import com.unifiedmedia.cms.pipeline.core.StorageAdapter;
import com.unifiedmedia.cms.pipeline.core.VfsFile;
import com.unifiedmedia.cms.pipeline.core.VfsUriResolver;
import com.unifiedmedia.cms.pipeline.storage.StorageAdapterRegistry;
import com.unifiedmedia.cms.pipeline.storage.StoragePaths;
import com.unifiedmedia.cms.repository.AssetAttachmentRepository;
import com.unifiedmedia.cms.repository.AssetFileRepository;
import com.unifiedmedia.cms.repository.MediaLibraryDirectoryRepository;
import com.unifiedmedia.cms.repository.StorageNodeRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.apache.tika.Tika;
import org.springframework.core.io.FileSystemResource;
import org.springframework.core.io.Resource;
import org.springframework.http.*;
import org.springframework.web.bind.annotation.*;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.util.Locale;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

/**
 * VFS 文件流代理接口。
 *
 * GET /api/vfs/proxy?uri={providerType}://{nodeId}/{path}
 *
 * - 支持本地存储节点：直接返回本地文件流
 * - 支持远程存储节点（WebDAV/MinIO/S3）：通过 StorageAdapter 下载后代理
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
    private final StorageAdapterRegistry adapterRegistry;
    private final com.unifiedmedia.cms.resources.RequestTemporaryFileCleanup temporaryFileCleanup;
    private final com.unifiedmedia.cms.content.ManagedFileReadService managedFiles;
    private final MediaLibraryDirectoryRepository libraryDirectories;
    private final AssetFileRepository assetFiles;
    private final AssetAttachmentRepository attachments;

    /**
     * 代理文件流。
     * 接收内部 VFS URI，解析为物理文件，返回给前端。
     */
    @GetMapping("/proxy")
    public ResponseEntity<Resource> proxyFile(
            @RequestParam(value = "uri", required = false) String encodedUri,
            jakarta.servlet.http.HttpServletRequest request) {

        if (encodedUri == null || encodedUri.isBlank()) {
            return ResponseEntity.badRequest().build();
        }

        // Spring 已按查询参数解码一次。再 URLDecoder 会把文件名的 + 改为空格，
        // 并把字面的 %20 改成空格，指向另一个文件。
        String vfsUri = encodedUri;

        VfsFile vfsFile = vfsUriResolver.resolve(vfsUri);
        if (vfsFile == null) {
            log.warn("[VfsProxy] Cannot resolve resource address");
            return ResponseEntity.notFound().build();
        }

        if (vfsFile.getStorageNodeId() == null) return ResponseEntity.notFound().build();
        StorageNode node;
        try {
            node = storageNodeRepository.findById(vfsFile.getStorageNodeId()).orElse(null);
        } catch (RuntimeException e) {
            // 无法确认节点与目录边界时，不继续尝试本地读取。
            return ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR).build();
        }
        if (node == null) return ResponseEntity.notFound().build();
        if (node.getProviderType() == null
                || !node.getProviderType().equalsIgnoreCase(vfsFile.getProviderType())) {
            return ResponseEntity.badRequest().build();
        }
        try {
            var managed=managedFiles.borrow(node,vfsFile);
            if (managed.isPresent()) {
                Path copy=managed.get();temporaryFileCleanup.releaseAfterResponse(request,copy);
                return ResponseEntity.ok().contentType(detectMediaType(copy.toFile(),vfsUri))
                        .cacheControl(CacheControl.noStore()).header("Accept-Ranges","bytes")
                        .contentLength(Files.size(copy)).body(new FileSystemResource(copy));
            }
        } catch (IllegalStateException failure) {
            return ResponseEntity.status(HttpStatus.CONFLICT).cacheControl(CacheControl.noStore()).build();
        } catch (Exception failure) {
            return ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR).build();
        }
        if ("LOCAL".equalsIgnoreCase(node.getProviderType())) {
            return tryLocalProxy(vfsFile, vfsUri, node);
        }
        // 远程节点的 localPath 不是本地读取授权，始终通过节点适配器获取文件。
        return remoteProxy(vfsFile, vfsUri, node, request);
    }

    /**
     * 仅代理已确认的本地节点；目录边界无法确认时失败关闭。
     */
    private ResponseEntity<Resource> tryLocalProxy(VfsFile vfsFile, String vfsUri, StorageNode node) {
        String localPath = vfsFile.getRemotePath();
        if (localPath == null || localPath.isBlank()) return ResponseEntity.notFound().build();
        File file;
        try {
            Path candidate = StoragePaths.local(localPath).toRealPath();
            if (!Files.isRegularFile(candidate) || !canReadLocalFile(node.getId(), candidate)) {
                return ResponseEntity.notFound().build();
            }
            file = candidate.toFile();
        } catch (NoSuchFileException e) {
            return ResponseEntity.notFound().build();
        } catch (IllegalArgumentException e) {
            return ResponseEntity.status(HttpStatus.BAD_REQUEST).build();
        } catch (IOException | RuntimeException e) {
            return ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR).build();
        }

        Resource resource = new FileSystemResource(file);
        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(detectMediaType(file, vfsUri));
        headers.setCacheControl(CacheControl.noStore());
        headers.set("Accept-Ranges", "bytes");
        return ResponseEntity.ok().headers(headers).body(resource);
    }

    private boolean canReadLocalFile(UUID nodeId, Path candidate) throws IOException {
        String canonicalPath = candidate.toString();
        if (assetFiles.existsByStorageNodeIdAndRemotePath(nodeId, canonicalPath)
                || attachments.existsByStorageNodeIdAndRelativePath(nodeId, canonicalPath)) {
            return true;
        }
        for (var directory : libraryDirectories.findByStorageNodeId(nodeId)) {
            Path root;
            try {
                root = StoragePaths.local(directory.getRootPath()).toRealPath();
            } catch (NoSuchFileException missing) {
                continue;
            }
            if (root.getParent() != null && Files.isDirectory(root) && candidate.startsWith(root)) return true;
        }
        return false;
    }

    /**
     * 远程节点代理：通过 StorageAdapter 下载文件到临时目录后返回给前端。
     * <p>
     * 适用于 WebDAV、MinIO、S3 等非本地存储节点的文件代理。
     */
    private ResponseEntity<Resource> remoteProxy(VfsFile vfsFile, String vfsUri, StorageNode node,
            jakarta.servlet.http.HttpServletRequest request) {
        try {
            StorageAdapter adapter = adapterRegistry.getAdapter(node.getProviderType());

            // 通过 adapter 下载到临时沙盒
            Path tempFile = adapter.downloadToSandbox(node, vfsFile, "vfs-proxy");
            temporaryFileCleanup.releaseAfterResponse(request, tempFile);
            File file = tempFile.toFile();

            if (!file.exists()) {
                log.warn("[VfsProxy] Downloaded file does not exist: {}", tempFile);
                return ResponseEntity.notFound().build();
            }

            Resource resource = new FileSystemResource(file);
            HttpHeaders headers = new HttpHeaders();
            headers.setContentType(detectMediaType(file, vfsUri));
            headers.setCacheControl(CacheControl.maxAge(CACHE_MAX_AGE, TimeUnit.SECONDS).cachePublic().immutable());
            headers.set("Accept-Ranges", "bytes");
            headers.setContentLength(file.length());

            log.debug("[VfsProxy] Remote proxy success: node={}, path={}, size={}",
                    node.getName(), vfsFile.getRemotePath(), file.length());
            return ResponseEntity.ok().headers(headers).body(resource);
        } catch (com.unifiedmedia.cms.storage.spi.StorageProviderException known) {
            throw known;
        } catch (Exception e) {
            log.error("[VfsProxy] Remote proxy failed: node={}, path={}", node.getName(), vfsFile.getRemotePath(), e);
            return ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR).build();
        }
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

}
