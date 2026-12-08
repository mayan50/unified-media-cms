package com.unifiedmedia.cms.metadata.cache;

import com.fasterxml.jackson.databind.*;
import com.unifiedmedia.cms.pipeline.spi.MetadataLookupCache;
import io.lettuce.core.*;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.*;
import java.util.concurrent.*;
import java.util.function.Supplier;

/** 结构化公共来源缓存；Lua 写入/清理代际屏障，清理绝不调用 FLUSHDB/FLUSHALL。 */
@Service
public class RedisMetadataLookupCache implements MetadataLookupCache {
    public record CacheRecord(String id, String source, String kind, String label, long byteSize, long createdAt, long expiresAt) {}
    private record Entry(CacheRecord summary, String payload) {}
    public record Cleanup(long deleted, long failed, long ignored) {}
    /** 只读诊断：仅 GET/TTL，不触发回源、不续期、不计命中；不回显正文或原始响应。 */
    public record Diagnosis(String id, boolean present, boolean payloadSafe, long ttlSeconds,
                            String source, String kind, String label, long byteSize, long createdAt, long expiresAt) {}
    private static final int MAX_PAYLOAD = 1024 * 1024;
    // KEYS[4]/ARGV[5] 是按来源的代际屏障：按来源清理后，清理期间在途的旧回源不能回填。
    private static final String PUT = "if (redis.call('GET',KEYS[1]) or '0')~=ARGV[1] or (redis.call('GET',KEYS[2]) or '0')~=ARGV[2] or (redis.call('GET',KEYS[4]) or '0')~=ARGV[5] then return 0 end redis.call('SET',KEYS[3],ARGV[3],'EX',ARGV[4]); return 1";
    private static final String REMOVE = "redis.call('SET',KEYS[1],ARGV[1],'EX',2592300); return redis.call('DEL',KEYS[2])";
    private final MetadataRedisConnection redis;
    private final String namespace;
    private final ObjectMapper mapper = new ObjectMapper();
    private final ConcurrentHashMap<String, CompletableFuture<Void>> flights = new ConcurrentHashMap<>();
    private final Semaphore slots = new Semaphore(128);
    private volatile MetadataCachePolicy policy;
    public RedisMetadataLookupCache(MetadataRedisConnection redis,
            @Value("${cms.metadata-cache.namespace:umcms:metadata:v1}") String namespace,
            @Value("${cms.metadata-cache.enabled:true}") boolean enabled,
            @Value("${cms.metadata-cache.ttl-seconds:86400}") long ttlSeconds) {
        if (!namespace.matches("[a-zA-Z0-9:_-]{8,80}")) throw new IllegalArgumentException("元数据缓存命名空间不合法");
        this.redis = redis; this.namespace = namespace; this.policy = new MetadataCachePolicy(enabled, ttlSeconds);
    }
    public MetadataCachePolicy policy() { return policy; }
    public void configure(MetadataCachePolicy value) { policy = Objects.requireNonNull(value); }
    public String status() { return redis.status(); }
    private String epochKey() { return namespace + ":epoch"; }
    private String sourceEpochKey(String source) { return namespace + ":srcepoch:" + source; }
    private String revisionKey(String id) { return namespace + ":rev:" + id; }
    private String entryKey(String id) { return namespace + ":entry:" + id; }
    private String read(String key) { return redis.execute(c -> c.get(key)); }
    private String generation(String key) { return Objects.requireNonNullElse(read(key), "0"); }
    private String identity(Lookup q) {
        try {
            String canonical = mapper.writeValueAsString(List.of(q.source(), q.kind(), q.contract(), new TreeMap<>(q.parameters())));
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(canonical.getBytes(StandardCharsets.UTF_8)));
        } catch (Exception e) { throw new IllegalStateException("元数据缓存标识无法生成"); }
    }
    private <T> T cached(String id, Codec<T> codec) {
        try {
            String raw = read(entryKey(id));
            if (raw == null || raw.length() > MAX_PAYLOAD * 2) return null;
            Entry entry = mapper.readValue(raw, Entry.class);
            if (!validSummary(entry.summary()) || !id.equals(entry.summary().id())
                    || !safe(mapper.readTree(entry.payload()), 0)) return null;
            T value = codec.decode(entry.payload());
            return codec.cacheable(value) ? value : null;
        } catch (Exception e) { return null; } // 损坏/Redis 故障均回源，不传播内部异常。
    }
    @Override public <T> T getOrLoad(Lookup lookup, Codec<T> codec, Supplier<T> loader) {
        MetadataCachePolicy current = policy;
        if (!current.enabled()) return loader.get();
        String id = identity(lookup);
        T hit = cached(id, codec);
        if (hit != null) return hit;
        if (!slots.tryAcquire()) return loader.get();
        var own = new CompletableFuture<Void>();
        var other = flights.putIfAbsent(id, own);
        if (other != null) {
            slots.release();
            try { other.get(120, TimeUnit.SECONDS); }
            catch (InterruptedException e) { Thread.currentThread().interrupt(); throw new IllegalStateException("元数据读取已中断"); }
            catch (ExecutionException | TimeoutException e) { return loader.get(); }
            hit = cached(id, codec);
            return hit != null ? hit : loader.get();
        }
        try {
            String epoch = null, revision = null, sourceEpoch = null;
            try { epoch = generation(epochKey()); revision = generation(revisionKey(id)); sourceEpoch = generation(sourceEpochKey(lookup.source())); }
            catch (RuntimeException ignored) { /* 有界回源，故障期间不写缓存。 */ }
            T value = loader.get(); // 来源异常不吞、不缓存；保持原调用失败语义。
            if (epoch != null && policy.enabled() && current.equals(policy) && codec.cacheable(value)) {
                try {
                    String payload = codec.encode(value);
                    int bytes = payload.getBytes(StandardCharsets.UTF_8).length;
                    if (bytes <= MAX_PAYLOAD && safe(mapper.readTree(payload), 0)) {
                        long now = System.currentTimeMillis();
                        CacheRecord summary = new CacheRecord(id, lookup.source(), lookup.kind(), lookup.label(), bytes, now, now + current.ttlSeconds() * 1000);
                        String json = mapper.writeValueAsString(new Entry(summary, payload));
                        String capturedEpoch = epoch, capturedRevision = revision, capturedSourceEpoch = sourceEpoch;
                        redis.execute(c -> c.eval(PUT, ScriptOutputType.INTEGER,
                                new String[]{epochKey(), revisionKey(id), entryKey(id), sourceEpochKey(lookup.source())},
                                capturedEpoch, capturedRevision, json, String.valueOf(current.ttlSeconds()), capturedSourceEpoch));
                    }
                } catch (Exception ignored) { /* 缓存保存失败不影响已成功取得的资料。 */ }
            }
            own.complete(null);
            return value;
        } catch (RuntimeException | Error e) { own.completeExceptionally(e); throw e; }
        finally { flights.remove(id, own); slots.release(); }
    }
    /** 不缓存凭据字段、带认证参数的 URL、小说正文或任意类型描述符。 */
    private boolean safe(JsonNode node, int depth) {
        if (depth > 24 || node == null) return false;
        if (node.isObject()) {
            var fields = node.fields();
            while (fields.hasNext()) {
                var field = fields.next();
                String key = field.getKey().replaceAll("[_-]", "").toLowerCase(Locale.ROOT);
                if (key.matches(".*(cookie|password|secret|token|authorization|credential|apikey).*" )
                        || Set.of("content", "body", "plaintext", "@class", "$secretref").contains(key)
                        || !safe(field.getValue(), depth + 1)) return false;
            }
        } else if (node.isArray()) { for (JsonNode child : node) if (!safe(child, depth + 1)) return false; }
        else if (node.isTextual()) {
            String text = node.asText();
            if (text.matches("(?is).*https?://[^\\s]*(@|[?&](token|key|secret|signature|auth|password)=).*")) return false;
        }
        return true;
    }
    public List<CacheRecord> records() {
        List<CacheRecord> records = new ArrayList<>();
        for (String key : entryKeys()) {
            String raw = read(key);
            if (raw == null || raw.length() > MAX_PAYLOAD * 2) continue;
            try {
                CacheRecord summary = mapper.readValue(raw, Entry.class).summary();
                if (validSummary(summary) && key.equals(entryKey(summary.id()))) records.add(summary);
            } catch (Exception ignored) { /* 管理摘要不回显损坏原文。 */ }
        }
        return List.copyOf(records);
    }
    private boolean validSummary(CacheRecord s) {
        return s != null && s.id() != null && s.id().matches("[0-9a-f]{64}")
                && s.source() != null && s.source().matches("[a-z][a-z0-9-]{1,63}")
                && Set.of("search", "detail").contains(s.kind())
                && s.label() != null && !s.label().isBlank() && s.label().length() <= 255
                && s.label().chars().noneMatch(c -> c < 32 || c == 127)
                && s.byteSize() >= 0 && s.byteSize() <= MAX_PAYLOAD
                && s.createdAt() > 0 && s.expiresAt() > s.createdAt()
                && s.expiresAt() > System.currentTimeMillis();
    }
    private Set<String> entryKeys() {
        Set<String> seen = new HashSet<>();
        ScanCursor cursor = ScanCursor.INITIAL;
        do {
            ScanCursor next = cursor;
            var scanned = redis.execute(c -> c.scan(next, ScanArgs.Builder.matches(namespace + ":entry:*").limit(100)));
            cursor = scanned;
            for (String key : scanned.getKeys()) {
                if (key.substring((namespace + ":entry:").length()).matches("[0-9a-f]{64}")) seen.add(key);
            }
        } while (!cursor.isFinished());
        return seen;
    }
    public Cleanup clear(Set<String> ids) {
        if (ids != null && (ids.isEmpty() || ids.size() > 500 || ids.stream().anyMatch(id -> id == null || !id.matches("[0-9a-f]{64}"))))
            throw new IllegalArgumentException("缓存清理范围不合法");
        if (ids == null) {
            // 先建立屏障；之后的旧填充即使正常返回也不能恢复已清理缓存。
            redis.execute(c -> c.set(epochKey(), UUID.randomUUID().toString()));
            // 清理依据受控键，而非摘要反序列化；损坏记录也必须可清理。
            ids = entryKeys().stream().map(key -> key.substring((namespace + ":entry:").length()))
                    .collect(java.util.stream.Collectors.toSet());
        }
        return deleteIds(ids);
    }
    private Cleanup deleteIds(java.util.Collection<String> ids) {
        long deleted = 0, failed = 0, ignored = 0;
        for (String id : ids) {
            try {
                Long result = redis.execute(c -> c.eval(REMOVE, ScriptOutputType.INTEGER,
                        new String[]{revisionKey(id), entryKey(id)}, UUID.randomUUID().toString()));
                if (result != null && result > 0) deleted++; else ignored++;
            } catch (RuntimeException e) { failed++; }
        }
        return new Cleanup(deleted, failed, ignored);
    }
    /** 仅清理指定来源的缓存条目，作用范围与按来源筛选的显示一致；不动其他来源，也不建立全局屏障。
     *  损坏记录无法判定来源时跳过，绝不误删其他来源。 */
    public Cleanup clearSource(String source) {
        if (source == null || !source.matches("[a-z][a-z0-9-]{1,63}")) throw new IllegalArgumentException("缓存来源不合法");
        // 先立本来源的代际屏障：正在回源但还没有 entry 的请求捕获的是旧值，放行后 PUT 会拒绝回填。
        // 只改该来源的键，不用全局 epoch，故其他来源在途请求照常落库。
        redis.execute(c -> c.set(sourceEpochKey(source), UUID.randomUUID().toString()));
        var ids = new ArrayList<String>();
        for (String key : entryKeys()) {
            String raw = read(key);
            if (raw == null) continue;
            try {
                CacheRecord summary = mapper.readValue(raw, Entry.class).summary();
                if (summary != null && source.equals(summary.source())) ids.add(key.substring((namespace + ":entry:").length()));
            } catch (Exception ignored) { /* 来源不可判定，保留。 */ }
        }
        return deleteIds(ids);
    }
    /** 单条诊断：读取摘要与真实 Redis 剩余 TTL，并核对内容是否通过安全过滤。
     *  GET/TTL 不续期；不调用 getOrLoad，故不触发上游刮削；无命中计数，故不计业务命中。 */
    public Diagnosis diagnose(String id) {
        if (id == null || !id.matches("[0-9a-f]{64}")) throw new IllegalArgumentException("缓存标识不合法");
        String key = entryKey(id);
        long ttl = redis.execute(c -> c.ttl(key));
        String raw = read(key);
        if (raw == null || ttl == -2) return new Diagnosis(id, false, false, ttl, null, null, null, 0, 0, 0);
        try {
            Entry entry = mapper.readValue(raw, Entry.class);
            CacheRecord s = entry.summary();
            boolean safe = validSummary(s) && id.equals(s.id()) && safe(mapper.readTree(entry.payload()), 0);
            return new Diagnosis(id, true, safe, ttl, s.source(), s.kind(), s.label(), s.byteSize(), s.createdAt(), s.expiresAt());
        } catch (Exception corrupt) {
            return new Diagnosis(id, true, false, ttl, null, null, null, 0, 0, 0);
        }
    }
}
