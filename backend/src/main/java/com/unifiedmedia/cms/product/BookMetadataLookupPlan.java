package com.unifiedmedia.cms.product;

import com.unifiedmedia.cms.organizer.spi.BookMetadataPlugin;
import com.unifiedmedia.cms.pipeline.spi.MetadataLookupCache;
import com.unifiedmedia.cms.pipeline.spi.PipelineResolvedSecret;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.*;
import java.util.function.Function;

/** Immutable effective lookup inputs. Persist inside the private run snapshot, never as a public DTO. */
public record BookMetadataLookupPlan(List<Query> queries) {
    public BookMetadataLookupPlan {
        queries = List.copyOf(queries);
        if (queries.stream().map(q -> q.source().sourceId()).distinct().count() != queries.size())
            throw new IllegalArgumentException("资料来源不能重复");
    }

    public record Query(BookMetadataStage.SourcePlan source, String title, String author,
                        String isbn, String externalId,int priority,Map<String,Object> values,
                        Map<String,Map<String,Object>> credentials) {
        public Query(BookMetadataStage.SourcePlan source,String title,String author,String isbn,String externalId,
                     int priority,Map<String,Object> cookieReference) {
            this(source,title,author,isbn,externalId,priority,Map.of(),
                    cookieReference.isEmpty()?Map.of():Map.of("cookie",cookieReference));
        }
        public Query {
            Objects.requireNonNull(source);
            if(priority < -1000 || priority > 1000)throw new IllegalArgumentException("资料来源优先级无效");
            var validated = new com.unifiedmedia.cms.plugin.NodeDefaultSettingsService.FrozenBookSettings(
                    source.pluginId(),source.version(),source.sourceId(),values,credentials);
            values=validated.values();credentials=validated.credentials();
        }
        @Override public String toString() { return "FrozenMetadataQuery"; }
    }

    /** Runtime services cannot replace the frozen query or cancellation policy. No secret is serialized. */
    public record Resources(MetadataLookupCache cache, Function<Map<String,Object>,PipelineResolvedSecret> credentials) {
        public Resources { Objects.requireNonNull(cache); Objects.requireNonNull(credentials); }
        @Override public String toString() { return "MetadataLookupResources"; }
    }

    public BookMetadataStage.Plan sources() {
        return new BookMetadataStage.Plan(queries.stream().map(Query::source).toList());
    }

    public BookMetadataPlugin.Input input(String sourceId, Resources resources, Runnable cancellation) {
        var query = queries.stream().filter(q -> q.source().sourceId().equals(sourceId)).findFirst()
                .orElseThrow(() -> new IllegalArgumentException("查询来源不属于本次冻结配置"));
        return new BookMetadataPlugin.Input(query.title(), query.author(), query.isbn(), query.externalId(),
                resources.cache(), ()->!query.credentials().containsKey("cookie")?null:
                    Objects.requireNonNull(resources.credentials().apply(query.credentials().get("cookie")),"冻结的来源凭据不可用"), cancellation,
                () -> borrow(query, resources, cancellation));
    }

    private static com.unifiedmedia.cms.pipeline.spi.PluginCallConfiguration borrow(Query query, Resources resources, Runnable cancellation) {
        cancellation.run();
        var leased = new LinkedHashMap<String,byte[]>();
        try {
            for (var entry : query.credentials().entrySet()) {
                cancellation.run();
                try (var secret = Objects.requireNonNull(resources.credentials().apply(entry.getValue()), "冻结的来源凭据不可用")) {
                    leased.put(entry.getKey(), secret.copyBytes());
                }
            }
            cancellation.run();
            return new com.unifiedmedia.cms.pipeline.spi.PluginCallConfiguration(query.values(), leased);
        } catch (RuntimeException | Error failure) {
            leased.values().forEach(bytes -> Arrays.fill(bytes, (byte) 0));
            throw failure;
        }
    }

    public BookMetadataStage.RecoveryScope scope(UUID runId, UUID taskId, String inputHash) {
        return new BookMetadataStage.RecoveryScope(runId, taskId, inputHash, fingerprint());
    }

    /** Ordered, length-delimited UTF-8; null and empty remain distinct. No map/JSON ordering dependency. */
    public String fingerprint() {
        try {
            var digest = MessageDigest.getInstance("SHA-256");
            add(digest, "book-metadata-lookup-v4");
            for (var query : queries) {
                add(digest, query.source().sourceId());
                add(digest, query.source().pluginId());
                add(digest, query.source().version());
                add(digest, Integer.toString(query.source().maxAttempts()));
                add(digest, Boolean.toString(query.source().continueOnFailure()));
                add(digest, query.title()); add(digest, query.author());
                add(digest, query.isbn()); add(digest, query.externalId());
                add(digest, Integer.toString(query.priority()));
                add(digest, Integer.toString(query.values().size()));
                for (var entry : new TreeMap<>(query.values()).entrySet()) {
                    add(digest,entry.getKey()); addValue(digest,entry.getValue());
                }
                add(digest, Integer.toString(query.credentials().size()));
                for (var entry : new TreeMap<>(query.credentials()).entrySet()) {
                    add(digest,entry.getKey()); add(digest,(String)entry.getValue().get("$secretRef"));
                }
            }
            return HexFormat.of().formatHex(digest.digest());
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException("查询配置指纹不可用", impossible);
        }
    }

    private static void add(MessageDigest digest, String value) {
        byte[] bytes = value == null ? new byte[0] : value.getBytes(StandardCharsets.UTF_8);
        digest.update(ByteBuffer.allocate(Integer.BYTES).putInt(value == null ? -1 : bytes.length).array());
        digest.update(bytes);
    }

    private static void addValue(MessageDigest digest, Object value) {
        if (value instanceof List<?> list) {
            add(digest,"list"); add(digest,Integer.toString(list.size()));
            list.forEach(item -> addValue(digest,item));
        } else if (value instanceof Number number) {
            add(digest,"number"); add(digest,new java.math.BigDecimal(number.toString()).stripTrailingZeros().toPlainString());
        } else if (value instanceof String text) { add(digest,"text"); add(digest,text); }
        else if (value instanceof Boolean flag) { add(digest,"boolean"); add(digest,flag.toString()); }
        else throw new IllegalArgumentException("资料来源配置值不合法");
    }

    @Override public String toString() { return "FrozenMetadataLookup[sources=" + queries.size() + "]"; }
}
