package com.unifiedmedia.cms.pipeline.spi;

import java.util.List;
import java.util.function.Predicate;

/** Plugins own their serializers; only shared callback types cross the cache SPI boundary. */
public final class MetadataJsonCodecs {
    private MetadataJsonCodecs() {}
    @FunctionalInterface public interface Encoder<T> { String encode(T value) throws Exception; }
    @FunctionalInterface public interface Decoder<T> { T decode(String json) throws Exception; }

    /** Only JDK/core types cross PF4J's loader boundary; Jackson stays inside its owning plugin. */
    public static <T> MetadataLookupCache.Codec<T> of(Encoder<T> encoder, Decoder<T> decoder, Predicate<T> usable) {
        return new MetadataLookupCache.Codec<>() {
            public String encode(T value) throws Exception { return encoder.encode(value); }
            public T decode(String json) throws Exception { return decoder.decode(json); }
            public boolean cacheable(T value) { return value != null && usable.test(value); }
        };
    }
    public static <T> MetadataLookupCache.Codec<List<T>> nonEmptyList(Encoder<List<T>> encoder, Decoder<List<T>> decoder) {
        return of(encoder, decoder, value -> !value.isEmpty());
    }
}
