package com.unifiedmedia.cms.controller;

import com.unifiedmedia.cms.library.service.CollectionMetadataService;
import com.unifiedmedia.cms.library.store.LibraryStoreFactory;
import com.unifiedmedia.cms.repository.MediaLibraryRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.UUID;

/**
 * 资源库可重建副本的真实占用（只读）。
 *
 * <p>统计范围仅限系统缓存目录与旧库历史缓存目录，正式资料、原书与正文永不参与。
 * 受保护副本计入占用但不计入可释放空间；任一位置不可读或核验不完整时标记为
 * {@code INCOMPLETE}，字节数返回 {@code null} 而不是 0，避免把未知值伪装成空。
 */
@RestController
@RequestMapping("/api/libraries/cache-usage")
@RequiredArgsConstructor
public class LibraryCacheUsageController {

    private final MediaLibraryRepository libraries;
    private final CollectionMetadataService metadataService;
    private final LibraryStoreFactory stores;

    public record Usage(UUID libraryId, String name, String cachePath, String legacyCachePath,
                        Long bytes, long files, Long protectedBytes, long protectedFiles,
                        Long reclaimableBytes, long pendingGroups, String state, String detail) {}

    @GetMapping
    public List<Usage> usage() {
        List<Usage> result = new ArrayList<>();
        for (var library : libraries.findAll()) {
            var cache = stores.cache(library);
            var legacy = stores.legacyCache(library);
            String cachePath = cache.cacheRoot().toString();
            String legacyPath = legacy == null ? null : legacy.cacheRoot().toString();
            String state = "COMPLETE";
            String detail = null;
            try {
                if (Files.isSymbolicLink(cache.cacheRoot())) {
                    state = "INCOMPLETE";
                    detail = "缓存位置被符号链接替换，未统计";
                } else if (Files.exists(cache.cacheRoot()) && !Files.isDirectory(cache.cacheRoot())) {
                    state = "INCOMPLETE";
                    detail = "缓存位置不是目录，未统计";
                }
                var usage = metadataService.cacheUsage(library.getId());
                if (!"COMPLETE".equals(usage.state())) {
                    state = usage.state();
                    detail = usage.detail();
                }
                result.add(new Usage(library.getId(), library.getName(), cachePath, legacyPath,
                        usage.bytes() < 0 ? null : usage.bytes(), usage.files(),
                        usage.protectedBytes() < 0 ? null : usage.protectedBytes(), usage.protectedFiles(),
                        usage.reclaimableBytes() < 0 ? null : usage.reclaimableBytes(),
                        usage.pendingGroups(), state, detail));
            } catch (RuntimeException failure) {
                result.add(new Usage(library.getId(), library.getName(), cachePath, legacyPath,
                        null, 0, null, 0, null, 0, "INCOMPLETE", "缓存占用读取失败"));
            }
        }
        result.sort(Comparator.comparing(Usage::name));
        return result;
    }
}
