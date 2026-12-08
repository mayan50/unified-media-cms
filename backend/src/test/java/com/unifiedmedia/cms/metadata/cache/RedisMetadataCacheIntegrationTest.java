package com.unifiedmedia.cms.metadata.cache;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.unifiedmedia.cms.pipeline.spi.*;
import org.junit.jupiter.api.*;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;
import static org.junit.jupiter.api.Assertions.*;

/** 真实 Redis；只删本类随机命名空间和自建旁路 marker，不清共享实例。无外部来源请求。 */
class RedisMetadataCacheIntegrationTest {
    private MetadataRedisConnection redis;
    private RedisMetadataLookupCache cache;
    private String namespace;
    private static final ObjectMapper CODEC_MAPPER=new ObjectMapper();
    private static final MetadataLookupCache.Codec<List<String>> CODEC = MetadataJsonCodecs.nonEmptyList(
            CODEC_MAPPER::writeValueAsString,json->CODEC_MAPPER.readValue(json,new TypeReference<List<String>>() {}));
    @BeforeEach void setup() {
        redis = new MetadataRedisConnection(System.getenv().getOrDefault("IT_REDIS_HOST", "127.0.0.1"),
                Integer.parseInt(System.getenv().getOrDefault("IT_REDIS_PORT", "6379")), 0, 500);
        namespace = "umcms:test:" + UUID.randomUUID().toString().replace("-", "");
        cache = new RedisMetadataLookupCache(redis, namespace, true, 86400);
        assertEquals("available", cache.status(), "本地真实 Redis 未启动");
    }
    @AfterEach void cleanup() {
        if (redis != null) {
            try {
                io.lettuce.core.ScanCursor cursor = io.lettuce.core.ScanCursor.INITIAL;
                do {
                    var current = cursor;
                    var page = redis.execute(c -> c.scan(current, io.lettuce.core.ScanArgs.Builder.matches(namespace + ":*").limit(100)));
                    cursor = page;
                    for (String key : page.getKeys()) redis.execute(c -> c.del(key));
                } while (!cursor.isFinished());
            } finally { redis.close(); }
        }
    }
    private MetadataLookupCache.Lookup query(String source, String title) {
        return new MetadataLookupCache.Lookup(source, "search", "test-1", Map.of("title",title), title);
    }
    private List<String> load(String source, String title, AtomicInteger count) {
        return cache.getOrLoad(query(source,title),CODEC,()->{ count.incrementAndGet(); return List.of("公共元数据"); });
    }
    @Test void hitsRoundTripAndNamespaceIsolation() {
        var calls = new AtomicInteger();
        assertEquals(List.of("公共元数据"),load("jjwxc","青山",calls));
        load("jjwxc","青山",calls); load("douban","青山",calls);
        assertEquals(2,calls.get()); assertEquals(2,cache.records().size());
        assertTrue(cache.records().stream().allMatch(r->r.expiresAt()-r.createdAt()==86400000));
        assertTrue(redis.execute(c->c.ttl(namespace+":entry:"+cache.records().get(0).id()))>86300);
    }
    @Test void disableBypassesAndExpiredEntryLoadsAgain() {
        var calls=new AtomicInteger(); load("jjwxc","青山",calls);
        String id=cache.records().get(0).id(); redis.execute(c->c.pexpire(namespace+":entry:"+id,0));
        load("jjwxc","青山",calls); assertEquals(2,calls.get());
        cache.configure(new MetadataCachePolicy(false,3600)); load("jjwxc","青山",calls); load("jjwxc","青山",calls);
        assertEquals(4,calls.get());
    }
    @Test void exceptionsEmptyAndSensitiveDataAreNeverCached() {
        assertThrows(IllegalStateException.class,()->cache.getOrLoad(query("jjwxc","失败"),CODEC,()->{throw new IllegalStateException("来源失败");}));
        cache.getOrLoad(query("jjwxc","无结果"),CODEC,List::of);
        var mapper=new ObjectMapper();
        var mapCodec=MetadataJsonCodecs.<Map<String,String>>of(mapper::writeValueAsString,
                json->mapper.readValue(json,new TypeReference<Map<String,String>>() {}),v->true);
        for(String field:List.of("cookie","apiKey","content","secretRef","password")) {
            cache.getOrLoad(query("jjwxc",field),mapCodec,()->Map.of(field,"fixture-only"));
        }
        cache.getOrLoad(query("jjwxc","认证地址"),mapCodec,()->Map.of("coverUrl","https://example.org/image?token=fixture"));
        assertTrue(cache.records().isEmpty());
    }
    @Test void clearOneBatchAllPreservesOtherApplicationAndReturnsCounts() {
        var calls=new AtomicInteger(); load("jjwxc","甲",calls); load("jjwxc","乙",calls); load("douban","丙",calls);
        List<String> ids=cache.records().stream().map(RedisMetadataLookupCache.CacheRecord::id).toList();
        assertEquals(1,cache.clear(Set.of(ids.get(0))).deleted()); assertEquals(2,cache.records().size());
        String marker=namespace+"-other-app:marker";
        redis.execute(c->c.set(marker,"keep"));
        try {
            assertEquals(2,cache.clear(Set.of(ids.get(1),ids.get(2))).deleted());
            load("jjwxc","丁",calls); assertEquals(1,cache.clear(null).deleted());
            assertEquals("keep",redis.execute(c->c.get(marker))); assertTrue(cache.records().isEmpty());
        } finally { redis.execute(c->c.del(marker)); }
    }
    @Test void singleClearDuringFillCannotResurrect() throws Exception { lateFill(false); }
    @Test void allClearDuringFillCannotResurrect() throws Exception { lateFill(true); }
    private void lateFill(boolean all) throws Exception {
        var entered=new CountDownLatch(1); var release=new CountDownLatch(1); var pool=Executors.newSingleThreadExecutor();
        try {
            var future=pool.submit(()->cache.getOrLoad(query("jjwxc","迟到"),CODEC,()->{
                entered.countDown(); try { if(!release.await(10,TimeUnit.SECONDS)) throw new IllegalStateException("测试超时"); }
                catch(InterruptedException e) {Thread.currentThread().interrupt();throw new IllegalStateException("中断");} return List.of("旧响应"); }));
            assertTrue(entered.await(5,TimeUnit.SECONDS));
            if(all) cache.clear(null);
            else {
                // 尚未落库的请求也要被单项清理屏障拦截。
                // 用规范 identity 与生产同一编码计算 ID，只用于控制清理中的未完成条目。
                String canonical=new ObjectMapper().writeValueAsString(List.of("jjwxc","search","test-1",new TreeMap<>(Map.of("title","迟到"))));
                String id=HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-256").digest(canonical.getBytes(java.nio.charset.StandardCharsets.UTF_8)));
                cache.clear(Set.of(id));
            }
            release.countDown(); assertEquals(List.of("旧响应"),future.get(10,TimeUnit.SECONDS)); assertTrue(cache.records().isEmpty());
        } finally {release.countDown();pool.shutdownNow();assertTrue(pool.awaitTermination(5,TimeUnit.SECONDS));}
    }
    @Test void concurrentLoadsMergeAndDecodeIndependentCopies() throws Exception {
        var calls=new AtomicInteger(); var started=new CountDownLatch(1); var release=new CountDownLatch(1);
        var pool=Executors.newFixedThreadPool(2);
        try {
            Callable<List<String>> action=()->cache.getOrLoad(query("jjwxc","并发"),CODEC,()->{
                calls.incrementAndGet();started.countDown();try{if(!release.await(5,TimeUnit.SECONDS))throw new IllegalStateException("超时");}catch(InterruptedException e){throw new IllegalStateException("中断");}return new ArrayList<>(List.of("资料"));});
            var first=pool.submit(action); assertTrue(started.await(5,TimeUnit.SECONDS)); var second=pool.submit(action); release.countDown();
            var a=first.get(5,TimeUnit.SECONDS);var b=second.get(5,TimeUnit.SECONDS);
            assertEquals(1,calls.get()); a.add("修改");assertEquals(List.of("资料"),b);
        }finally{release.countDown();pool.shutdownNow();assertTrue(pool.awaitTermination(5,TimeUnit.SECONDS));}
    }
    @Test void malformedEntryFallsBackWithoutPayloadExposure() {
        var calls=new AtomicInteger();load("jjwxc","损坏",calls);String id=cache.records().get(0).id();
        redis.execute(c->c.set(namespace+":entry:"+id,"invalid fixture"));
        assertEquals(List.of("公共元数据"),load("jjwxc","损坏",calls));assertEquals(2,calls.get());
    }
    @Test void clearAllAlsoRemovesMalformedEntries() {
        String key=namespace+":entry:"+"f".repeat(64);
        redis.execute(c->c.set(key,"invalid fixture"));
        assertTrue(cache.records().isEmpty());
        assertEquals(1,cache.clear(null).deleted());
        assertNull(redis.execute(c->c.get(key)));
    }
    @Test void clearSourceOnlyRemovesThatSourceAndPreservesOthers() {
        var calls=new AtomicInteger(); load("jjwxc","甲",calls); load("jjwxc","乙",calls); load("douban","丙",calls);
        assertEquals(2,cache.clearSource("jjwxc").deleted());
        assertEquals(1,cache.records().size());
        assertEquals("douban",cache.records().get(0).source());
        assertEquals(0,cache.clearSource("jjwxc").deleted());
    }
    @Test void sourceClearDuringFillBlocksLateWriteAndKeepsOtherSource() throws Exception {
        CountDownLatch enteredA=new CountDownLatch(1), enteredB=new CountDownLatch(1), release=new CountDownLatch(1);
        var pool=Executors.newFixedThreadPool(2);
        try {
            var jjwxc=pool.submit(()->cache.getOrLoad(query("jjwxc","在途甲"),CODEC,()->{
                enteredA.countDown(); awaitLatch(release); return List.of("旧资料甲"); }));
            var douban=pool.submit(()->cache.getOrLoad(query("douban","在途乙"),CODEC,()->{
                enteredB.countDown(); awaitLatch(release); return List.of("资料乙"); }));
            assertTrue(enteredA.await(5,TimeUnit.SECONDS));
            assertTrue(enteredB.await(5,TimeUnit.SECONDS));
            // 两个回源都还没生成 entry：按来源清理必须拦住该来源的旧回填，且不误伤其他来源。
            assertTrue(cache.records().isEmpty());
            assertEquals(0,cache.clearSource("jjwxc").deleted());
            release.countDown();
            assertEquals(List.of("旧资料甲"),jjwxc.get(10,TimeUnit.SECONDS));
            assertEquals(List.of("资料乙"),douban.get(10,TimeUnit.SECONDS));
            var remaining=cache.records();
            assertEquals(1,remaining.size());
            assertEquals("douban",remaining.get(0).source());
            // 清理后的新请求仍可正常回源并落库，屏障不是永久禁用该来源。
            var calls=new AtomicInteger();
            assertEquals(List.of("公共元数据"),load("jjwxc","在途甲",calls));
            assertEquals(1,calls.get());
            assertEquals(2,cache.records().size());
        } finally { release.countDown(); pool.shutdownNow(); assertTrue(pool.awaitTermination(5,TimeUnit.SECONDS)); }
    }
    private static void awaitLatch(CountDownLatch latch) {
        try { if(!latch.await(10,TimeUnit.SECONDS)) throw new IllegalStateException("测试超时"); }
        catch(InterruptedException e){ Thread.currentThread().interrupt(); throw new IllegalStateException("中断"); }
    }
    @Test void diagnosisReadsRealTtlWithoutRenewingOrLoading() {
        var calls=new AtomicInteger(); load("jjwxc","诊断",calls);
        String id=cache.records().get(0).id(); String key=namespace+":entry:"+id;
        long before=redis.execute(c->c.ttl(key));
        var diagnosis=cache.diagnose(id);
        assertTrue(diagnosis.present()); assertTrue(diagnosis.payloadSafe());
        assertEquals("jjwxc",diagnosis.source()); assertEquals("search",diagnosis.kind());
        assertTrue(diagnosis.ttlSeconds()>0);
        long after=redis.execute(c->c.ttl(key));
        assertTrue(after<=before,"诊断不得续期缓存寿命");
        assertEquals(1,calls.get(),"诊断不得触发回源");
    }
    @Test void diagnosisOfMissingOrCorruptEntryIsExplicit() {
        var missing=cache.diagnose("e".repeat(64));
        assertFalse(missing.present());
        var calls=new AtomicInteger(); load("jjwxc","损坏诊断",calls); String id=cache.records().get(0).id();
        redis.execute(c->c.set(namespace+":entry:"+id,"invalid fixture"));
        var corrupt=cache.diagnose(id);
        assertTrue(corrupt.present()); assertFalse(corrupt.payloadSafe());
    }
    @Test void transientCommandFailureRecoversDespiteContinuousPolling() {
        String key=namespace+":fixture";
        redis.execute(c->c.set(key,"wrong-type"));
        assertThrows(IllegalStateException.class,()->redis.execute(c->c.lrange(key,0,-1)));
        org.awaitility.Awaitility.await().atMost(Duration.ofSeconds(8))
                .until(()->"available".equals(cache.status()));
        var calls=new AtomicInteger();load("jjwxc","恢复",calls);load("jjwxc","恢复",calls);
        assertEquals(1,calls.get());
    }
    @Test void unconfiguredAndUnavailableAreBounded() {
        var none=new MetadataRedisConnection("",6379,0,500);
        try {var unavailable=new RedisMetadataLookupCache(none,namespace+":none",true,86400);assertEquals("notConfigured",unavailable.status());assertEquals(List.of("回源"),unavailable.getOrLoad(query("jjwxc","离线"),CODEC,()->List.of("回源")));}
        finally{none.close();}
        try(var server=new java.net.ServerSocket(0)) {
            var bad=new MetadataRedisConnection("127.0.0.1",server.getLocalPort(),0,100);
            try {
                var fallback=new RedisMetadataLookupCache(bad,namespace+":bad",true,86400);
                assertTimeoutPreemptively(Duration.ofSeconds(3),()->assertEquals(List.of("回源"),fallback.getOrLoad(query("jjwxc","故障"),CODEC,()->List.of("回源"))));
                assertEquals("unavailable",fallback.status());
            }finally{bad.close();}
        }catch(java.io.IOException e){throw new IllegalStateException("测试套接字失败",e);}
    }
}
