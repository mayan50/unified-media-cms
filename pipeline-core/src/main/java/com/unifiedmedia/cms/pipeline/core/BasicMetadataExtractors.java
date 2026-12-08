package com.unifiedmedia.cms.pipeline.core;

import com.unifiedmedia.cms.pipeline.spi.BasicMetadataExtractor;

import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** One plugin's format dispatch. Not a second pipeline, format sniffer or best-effort fallback. */
public final class BasicMetadataExtractors {
    private final Map<MediaFormat, BasicMetadataExtractor> extractors;

    public BasicMetadataExtractors(List<? extends BasicMetadataExtractor> implementations) {
        var formats = new EnumMap<MediaFormat, BasicMetadataExtractor>(MediaFormat.class);
        for (var implementation : List.copyOf(implementations)) {
            MediaFormat format = implementation.format();
            if (format == null || format == MediaFormat.UNKNOWN || formats.putIfAbsent(format, implementation) != null)
                throw new IllegalArgumentException("基础信息提取格式缺失或重复");
        }
        if (formats.isEmpty()) throw new IllegalArgumentException("基础信息提取未提供格式实现");
        extractors = Map.copyOf(formats);
    }

    public Set<MediaFormat> formats() { return extractors.keySet(); }

    public BasicMetadataExtractor.Result extract(BasicMetadataExtractor.Input input) {
        var extractor = extractors.get(input.format());
        if (extractor == null) throw new IllegalArgumentException("尚无适用于此格式的基础信息提取实现");
        var result = java.util.Objects.requireNonNull(extractor.extract(input), "提取器必须返回显式空结果");
        result.evidence().forEach((field, evidence) -> evidence.forEach(item -> {
            if (item.source() == BasicMetadataExtractor.EvidenceSource.EMBEDDED_METADATA) {
                if (!input.embeddedMetadata().containsKey(field)) throw new IllegalArgumentException("文件内资料证据字段不存在");
            } else {
                int length = item.source() == BasicMetadataExtractor.EvidenceSource.FILE_NAME
                        ? input.logicalName().length() : input.frontMatter().length();
                if (item.start() == item.end() || item.end() > length)
                    throw new IllegalArgumentException("提取证据越过输入边界");
            }
        }));
        return result;
    }
}
