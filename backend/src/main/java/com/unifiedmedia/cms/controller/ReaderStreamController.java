package com.unifiedmedia.cms.controller;

import com.unifiedmedia.cms.document.pdf.PdfBookPackage;
import com.unifiedmedia.cms.entity.AssetFile;
import com.unifiedmedia.cms.pipeline.core.DigestUtil;
import com.unifiedmedia.cms.pipeline.core.VfsFile;
import com.unifiedmedia.cms.pipeline.spi.FileContentCache;
import com.unifiedmedia.cms.pipeline.storage.StorageAdapterRegistry;
import com.unifiedmedia.cms.resources.RequestTemporaryFileCleanup;
import com.unifiedmedia.cms.resources.SourceFileCacheIdentity;
import com.unifiedmedia.cms.repository.AssetFileRepository;
import com.unifiedmedia.cms.repository.StorageNodeRepository;
import jakarta.servlet.http.HttpServletRequest;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.core.io.FileSystemResource;
import org.springframework.http.*;
import org.springframework.web.bind.annotation.*;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/** Original-format reading, through the same storage access and managed cache as downloads. */
@Slf4j
@RestController
@RequiredArgsConstructor
@RequestMapping("/api/assets/{assetId}/reader-source")
public class ReaderStreamController {
    private static final Set<String> READER_FORMATS = Set.of("EPUB", "PDF", "TXT", "CBZ", "MP3", "M4B");
    private final AssetFileRepository files;
    private final StorageNodeRepository nodes;
    private final StorageAdapterRegistry adapters;
    private final FileContentCache cache;
    private final RequestTemporaryFileCleanup cleanup;

    @GetMapping("/{fileId}/{fileName}")
    public ResponseEntity<?> stream(@PathVariable UUID assetId, @PathVariable UUID fileId,
                                    @PathVariable String fileName, HttpServletRequest request) {
        AssetFile file = files.findById(fileId).filter(f -> assetId.equals(f.getAssetId())).orElse(null);
        if (file == null) return error(404, "阅读文件不存在或不属于该作品");
        if (file.getMediaFormat() == null || !READER_FORMATS.contains(file.getMediaFormat()))
            return error(400, "该格式暂不支持在线阅读");
        boolean audio = "MP3".equals(file.getMediaFormat()) || "M4B".equals(file.getMediaFormat());
        if (audio && (!"VALID".equals(file.getPublicationState()) || !Boolean.TRUE.equals(file.getMediaDetails().get("audiobook"))))
            return error(404, "音轨不可播放");
        if (file.getStorageNodeId() == null || file.getRemotePath() == null)
            return error(409, "文件存储位置缺失");
        var node = nodes.findById(file.getStorageNodeId()).orElse(null);
        if (node == null) return error(404, "存储节点不存在");
        if (Boolean.TRUE.equals(node.getIsMaintaining())) return error(409, "存储节点正在维护，请稍后重试");
        try {
            var adapter = adapters.getAdapter(node.getProviderType());
            VfsFile source = VfsFile.builder().storageNodeId(node.getId()).providerType(node.getProviderType())
                    .remotePath(file.getRemotePath()).fileName(file.getFileName()).contentHash(file.getContentHash())
                    .size(file.getFileSize()).build();
            // Every access goes through the current node; cached cloud content is not an authorization bypass.
            Path candidate = adapter.downloadToSandbox(node, source, "online-reading");
            if (!adapter.isLocalZeroCopy()) cleanup.releaseAfterResponse(request, candidate);
            if (!Files.isRegularFile(candidate)) return error(404, "原始文件不存在");
            if (audio && file.getFileSize() != null && Files.size(candidate) != file.getFileSize())
                return error(409, "音频文件大小已变化，请重新整理");
            if (!audio && file.getContentHash() != null && !file.getContentHash().equals(DigestUtil.computeContentHash(candidate)))
                return error(409, "文件内容已变化，请重新扫描后阅读");
            String encoding = file.getContentEncoding() == null ? "IDENTITY" : file.getContentEncoding();
            var response = ResponseEntity.ok().contentType(mediaType(file.getMediaFormat()))
                    .header(HttpHeaders.ACCESS_CONTROL_EXPOSE_HEADERS,
                            "Accept-Ranges, Content-Range, Content-Encoding, Content-Length, Content-Disposition")
                    .header("X-Content-Type-Options", "nosniff")
                    .header(HttpHeaders.CONTENT_DISPOSITION, ContentDisposition.inline()
                            .filename(file.getFileName() == null ? fileName : file.getFileName(),
                                    java.nio.charset.StandardCharsets.UTF_8).build().toString())
                    .cacheControl(CacheControl.noStore());
            if ("TXT".equals(file.getMediaFormat()) && "GZIP".equals(encoding))
                return response.header(HttpHeaders.CONTENT_ENCODING, "gzip").body(Files.readAllBytes(candidate));
            Path served = candidate;
            if ("PDF_PACKAGE_V1".equals(encoding)) {
                String hash = DigestUtil.computeContentHash(candidate);
                served = cache.acquire(SourceFileCacheIdentity.forVersion(node, file.getRemotePath(),
                        "reader-pdf-v1:" + hash, "阅读原页.pdf"), target -> PdfBookPackage.copyPdf(candidate, target));
                cleanup.releaseAfterResponse(request, served);
            }
            return response.header(HttpHeaders.ACCEPT_RANGES, "bytes").body(new FileSystemResource(served));
        } catch (com.unifiedmedia.cms.storage.spi.StorageProviderException failure) {
            throw failure;
        } catch (java.nio.file.NoSuchFileException failure) {
            return error(404, "原始文件不存在");
        } catch (IllegalArgumentException failure) {
            return error(400, "文件路径或存储配置不合法");
        } catch (Exception failure) {
            log.warn("[ReaderStream] output unavailable asset={} file={} reason={}", assetId, fileId,
                    failure.getClass().getSimpleName());
            return error(409, "阅读文件暂不可用，请检查存储连接或重新扫描");
        }
    }

    private static ResponseEntity<?> error(int status, String message) {
        return ResponseEntity.status(status).cacheControl(CacheControl.noStore()).body(Map.of("message", message));
    }
    private static MediaType mediaType(String format) {
        return switch (format) {
            case "EPUB" -> MediaType.parseMediaType("application/epub+zip");
            case "PDF" -> MediaType.APPLICATION_PDF;
            case "CBZ" -> MediaType.parseMediaType("application/vnd.comicbook+zip");
            case "MP3" -> MediaType.parseMediaType("audio/mpeg");
            case "M4B" -> MediaType.parseMediaType("audio/mp4");
            default -> MediaType.APPLICATION_OCTET_STREAM;
        };
    }
}
