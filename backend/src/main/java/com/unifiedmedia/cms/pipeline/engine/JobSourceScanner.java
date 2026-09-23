package com.unifiedmedia.cms.pipeline.engine;

import com.unifiedmedia.cms.entity.StorageNode;
import com.unifiedmedia.cms.pipeline.core.FileUtil;
import com.unifiedmedia.cms.pipeline.core.MediaFormat;
import com.unifiedmedia.cms.pipeline.core.MediaFormatSniffer;
import com.unifiedmedia.cms.pipeline.core.VfsFile;
import com.unifiedmedia.cms.pipeline.storage.StorageAdapterRegistry;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.util.List;

/**
 * Job 级源文件扫描器 — 纯 Java 组件，非 PipelineNode。
 * <p>
 * 将物理判定（文件 vs 目录）完全下放给 {@link com.unifiedmedia.cms.pipeline.core.StorageAdapter}，
 * 只负责调用适配器获取文件列表 + 统一格式嗅探 + 过滤 UNKNOWN。
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class JobSourceScanner {

    private final StorageAdapterRegistry adapterRegistry;
    private final MediaFormatSniffer formatSniffer;

    /**
     * 扫描源路径，返回经过深度嗅探和格式过滤的文件列表。
     * 不关心 path 是文件还是目录 — 由底层 Adapter 物理判定。
     */
    public List<VfsFile> scanFiles(StorageNode storageNode, String path) {
        var adapter = adapterRegistry.getAdapter(storageNode.getProviderType());
        List<VfsFile> rawFiles = adapter.listFiles(storageNode, path);

        List<VfsFile> result = new java.util.ArrayList<>();
        for (VfsFile f : rawFiles) {
            if (f.isDirectory()) continue;

            // 清洗 fileName 中的不规范字符（全角空格→半角空格等），
            // 用于日志显示和后续本地落盘时的文件名。
            // 注意：remotePath 不清洗 — 它是服务器上的真实路径，必须原样保留。
            String sanitized = FileUtil.sanitizeFileName(f.getFileName());
            if (!sanitized.equals(f.getFileName())) {
                log.info("[JobSourceScanner] Sanitized filename: '{}' → '{}'", f.getFileName(), sanitized);
                f.setFileName(sanitized);
            }

            log.debug("[JobSourceScanner] File: {} | mimeType={} | format={} | providerType={}",
                f.getFileName(), f.getMimeType(), f.getFormat(), f.getProviderType());
            if (f.getMimeType() == null || f.getMimeType().isBlank()) {
                String mime = formatSniffer.probeMimeType(f, adapter);
                f.setMimeType(mime);
                f.setFormat(MediaFormat.fromMimeType(mime));
                log.debug("[JobSourceScanner] After sniff: {} | mimeType={} | format={}", f.getFileName(), f.getMimeType(), f.getFormat());
            }
            if (f.getFormat() != MediaFormat.UNKNOWN) {
                result.add(f);
            } else {
                log.warn("[JobSourceScanner] Skipped UNKNOWN format: {}", f.getFileName());
            }
        }
        log.info("[JobSourceScanner] Scanned {} files ({} valid) in {}", rawFiles.size(), result.size(), path);
        return result;
    }
}
