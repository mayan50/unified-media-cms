package com.unifiedmedia.cms.pipeline.spi;

import java.util.Map;
import java.util.function.Supplier;

/** 来源公共元数据的读取边界。插件不依赖 Redis；不用于正文、凭据或人工决议。 */
public interface MetadataLookupCache {
    record Lookup(String source, String kind, String contract, Map<String, String> parameters, String label) {
        public Lookup {
            if (source == null || !source.matches("[a-z][a-z0-9-]{1,63}")
                    || !("search".equals(kind) || "detail".equals(kind))
                    || contract == null || !contract.matches("[a-z0-9-]{1,64}"))
                throw new IllegalArgumentException("元数据缓存请求不合法");
            parameters = Map.copyOf(parameters);
            if (parameters.size() > 8 || parameters.entrySet().stream().anyMatch(e ->
                    !e.getKey().matches("[a-zA-Z]{1,32}") || e.getValue().length() > 512
                            || e.getValue().codePoints().anyMatch(c -> c < 32 || c == 127)))
                throw new IllegalArgumentException("元数据缓存参数不合法");
            if (label == null || label.isBlank() || label.length() > 255
                    || label.codePoints().anyMatch(c -> c < 32 || c == 127))
                throw new IllegalArgumentException("元数据缓存摘要不合法");
        }
        @Override public String toString() { return "MetadataLookup{" + source + "," + kind + "}"; }
    }
    interface Codec<T> {
        String encode(T value) throws Exception;
        T decode(String json) throws Exception;
        boolean cacheable(T value);
    }
    <T> T getOrLoad(Lookup lookup, Codec<T> codec, Supplier<T> loader);
    static MetadataLookupCache none() {
        return new MetadataLookupCache() {
            public <T> T getOrLoad(Lookup lookup, Codec<T> codec, Supplier<T> loader) { return loader.get(); }
        };
    }
}
