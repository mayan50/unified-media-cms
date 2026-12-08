package com.unifiedmedia.cms.pipeline.spi;

import com.unifiedmedia.cms.pipeline.core.EnrichmentResult;
import com.unifiedmedia.cms.pipeline.core.FieldValue;
import com.unifiedmedia.cms.pipeline.core.MediaFormat;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * Format implementation inside a basic-metadata plugin. No host, database, filesystem or
 * provider SDK dependency. Readers prepare the bounded input; the existing metadata merge
 * and publication path, not an extractor, decides how results are persisted.
 */
public interface BasicMetadataExtractor {
    MediaFormat format();
    Result extract(Input input);

    /** Text evidence is front matter, never an implicit license to upload a whole document. */
    record Input(MediaFormat format, String logicalName, String frontMatter,
                 Map<String, FieldValue> embeddedMetadata) {
        public static final int MAX_FRONT_MATTER_CHARS = 65_536;
        public Input {
            Objects.requireNonNull(format, "格式不能为空");
            if (logicalName == null || logicalName.isBlank() || logicalName.length() > 512
                    || logicalName.contains("/") || logicalName.contains("\\")
                    || logicalName.codePoints().anyMatch(Character::isISOControl))
                throw new IllegalArgumentException("提取输入须为逻辑文件名，不能包含路径");
            if (frontMatter == null || frontMatter.length() > MAX_FRONT_MATTER_CHARS)
                throw new IllegalArgumentException("提取头部资料超过边界");
            embeddedMetadata = Map.copyOf(Objects.requireNonNull(embeddedMetadata));
            if (embeddedMetadata.size() > 64) throw new IllegalArgumentException("文件内资料字段过多");
        }
        @Override public String toString() {
            return "BasicMetadataInput{format=" + format + ", content=***, fields=" + embeddedMetadata.size() + "}";
        }
    }

    enum EvidenceSource { EMBEDDED_METADATA, FILE_NAME, FRONT_MATTER, END_MATTER }

    /** UTF-16 offsets into the named input; END_MATTER uses the final 4096 characters. Embedded uses its field key. */
    record Evidence(EvidenceSource source, int start, int end) {
        public Evidence {
            Objects.requireNonNull(source);
            if (start < 0 || end < start || end > Input.MAX_FRONT_MATTER_CHARS)
                throw new IllegalArgumentException("提取证据位置不合法");
            if (source == EvidenceSource.EMBEDDED_METADATA && (start != 0 || end != 0))
                throw new IllegalArgumentException("文件内资料证据使用字段名，不使用文字位置");
        }
    }

    /** Empty fields mean no result. Confidence is evidence quality, not a model's self rating. */
    record Result(EnrichmentResult metadata, Map<String, List<Evidence>> evidence) {
        public Result {
            Objects.requireNonNull(metadata);
            metadata = new EnrichmentResult(metadata.source(), Map.copyOf(metadata.fields()), metadata.sourcePriority());
            Map<String, List<Evidence>> copy = new LinkedHashMap<>();
            evidence.forEach((key, value) -> copy.put(key, List.copyOf(value)));
            evidence = Map.copyOf(copy);
            if (!metadata.fields().keySet().equals(evidence.keySet())
                    || evidence.values().stream().anyMatch(List::isEmpty))
                throw new IllegalArgumentException("每个提取字段必须声明证据");
        }
        @Override public String toString() { return "BasicMetadataResult{fields=" + metadata.fields().size() + ", values=***}"; }
    }
}
