package com.unifiedmedia.cms.plugins.storage115;
import com.unifiedmedia.cms.pipeline.core.*;
import com.unifiedmedia.cms.storage.spi.StorageProviderException;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;
import java.net.http.HttpHeaders;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.atomic.*;
import static org.junit.jupiter.api.Assertions.*;
import static com.unifiedmedia.cms.storage.spi.StorageProviderException.Code.*;

/**
 * 2026-11-23 修复轮：115 发布/回读失败的真实原因曾被 {@code catch(Exception)->UNAVAILABLE}
 * 吞掉（拉模拉样回读超时被压成"请检查来源可访问性"）。本组固定新的分类合同：
 * 连接失败带连接证据、读取超时带确认超时证据（授权有限重试）、明确限频带等待秒数，
 * 且任何分类文本都不携带 URL/Cookie/原始报文。
 */
class Cloud115FailureClassificationTest {
    static final String COOKIE="UID=12345_A1_fixture; CID=fixture; SEID=fixture";
    static final byte[] TEXT="第一章\n115插件测试正文。".getBytes(StandardCharsets.UTF_8);
    @TempDir Path root;

    @Test void transportCausesAreClassifiedWithoutLosingEvidence(){
        var timeout=Cloud115Download.classified(new java.net.http.HttpTimeoutException("request timed out"),0);
        assertEquals(UNAVAILABLE,timeout.code());assertTrue(timeout.confirmedTimeout());assertFalse(timeout.toString().contains("request timed out"));
        var wrapped=Cloud115Download.classified(new ExecutionException(new java.net.http.HttpTimeoutException("secret url")),0);
        assertTrue(wrapped.confirmedTimeout(),"ExecutionException 内的真实原因必须展开");
        var connectTimeout=Cloud115Download.classified(new java.net.http.HttpConnectTimeoutException("connect"),0);
        assertEquals(StorageProviderException.ConnectionFailure.CONNECT_TIMEOUT,connectTimeout.connectionFailure());
        assertFalse(connectTimeout.confirmedTimeout(),"连接建立失败不是读取超时，走既有 read 重试语义");
        var refused=Cloud115Download.classified(new java.net.ConnectException("127.0.0.1:1"),0);
        assertEquals(StorageProviderException.ConnectionFailure.CONNECT_FAILED,refused.connectionFailure());
        var dns=Cloud115Download.classified(new java.net.UnknownHostException("fixture.invalid"),0);
        assertEquals(StorageProviderException.ConnectionFailure.DNS_FAILURE,dns.connectionFailure());
        var grace=Cloud115Download.classified(new java.util.concurrent.TimeoutException(),95);
        assertTrue(grace.confirmedTimeout());assertTrue(grace.getMessage().contains("95秒"),"宽限期超时如实报出等待窗口");
        var known=new StorageProviderException(CONFLICT,"已知分类原样透传");
        assertSame(known,Cloud115Download.classified(known,0));
        var unknown=Cloud115Download.classified(new RuntimeException("vendor body with signature=secret"),0);
        assertEquals(UNAVAILABLE,unknown.code());assertFalse(unknown.confirmedTimeout());
        assertEquals("UNAVAILABLE",unknown.getMessage(),"未知原因只保留稳定代码，不透出原始报文");
    }

    @Test void uploadTransportPreservesHttp429AndClassifiesConnectionAndTransferFailures() throws Exception {
        var address = java.net.InetAddress.getByName("127.0.0.1");
        var server = com.sun.net.httpserver.HttpServer.create(new java.net.InetSocketAddress(address,0),0);
        var finish = new java.util.concurrent.CountDownLatch(1);
        server.createContext("/upload", exchange -> {
            try (exchange) {
                String retry = exchange.getRequestURI().getQuery();
                if (retry.equals("timeout")) {
                    try {finish.await(5,java.util.concurrent.TimeUnit.SECONDS);}
                    catch(InterruptedException interrupted){Thread.currentThread().interrupt();}
                    return;
                }
                if(retry.equals("date"))retry=java.time.format.DateTimeFormatter.RFC_1123_DATE_TIME
                        .format(java.time.ZonedDateTime.now(java.time.ZoneOffset.UTC).plusSeconds(90));
                exchange.getResponseHeaders().set("Retry-After",retry);
                exchange.sendResponseHeaders(429,-1);
            }
        });
        server.start();
        String url="http://127.0.0.1:"+server.getAddress().getPort()+"/upload?";
        var network=new Cloud115Upload.Network();
        try {
            for(String after:List.of("120","date","malformed")){
                var failure=assertThrows(StorageProviderException.class,()->network.send(uploadRequest(url+after,3),3));
                assertEquals(RATE_LIMITED,failure.code());
                if(after.equals("120"))assertEquals(120,failure.retryAfterSeconds());
                if(after.equals("date"))assertTrue(failure.retryAfterSeconds()>60&&failure.retryAfterSeconds()<=90);
            }
            var timeout=assertThrows(StorageProviderException.class,()->network.send(uploadRequest(url+"timeout",1),3));
            assertTrue(timeout.confirmedTimeout());
        }finally{
            finish.countDown();
            server.stop(0);
        }
        var refused=assertThrows(StorageProviderException.class,()->network.send(uploadRequest(url+"closed",2),3));
        assertEquals(StorageProviderException.ConnectionFailure.CONNECT_FAILED,refused.connectionFailure());
    }

    private static java.net.http.HttpRequest uploadRequest(String url,int timeoutSeconds) {
        return java.net.http.HttpRequest.newBuilder(java.net.URI.create(url)).timeout(Duration.ofSeconds(timeoutSeconds))
                .POST(java.net.http.HttpRequest.BodyPublishers.ofByteArray(TEXT)).build();
    }

    @Test void nonRedirectionStatusCarriesRateLimitWaitTime(){
        var headers=HttpHeaders.of(Map.of("Retry-After",List.of("120")),(a,b)->true);
        var limited=Cloud115Download.status(429,headers);
        assertEquals(RATE_LIMITED,limited.code());assertEquals(120,limited.retryAfterSeconds());
        // FIX-01 复核七轮组2：无 Retry-After 的 403/405 归 SERVICE_REJECTED（原因待确认），不统一归限流；
        // 携带明确 Retry-After 的 403/405 仍按 RATE_LIMITED 保留冷却语义。
        var rejected403=Cloud115Download.status(403,HttpHeaders.of(Map.of(),(a,b)->true));
        assertEquals(SERVICE_REJECTED,rejected403.code());
        assertTrue(rejected403.getMessage().contains("403")&&rejected403.getMessage().contains("原因待确认"));
        var rejected405=Cloud115Download.status(405,HttpHeaders.of(Map.of(),(a,b)->true));
        assertEquals(SERVICE_REJECTED,rejected405.code());
        assertTrue(rejected405.getMessage().contains("405")&&rejected405.getMessage().contains("原因待确认"));
        var limited403=Cloud115Download.status(403,headers);
        assertEquals(RATE_LIMITED,limited403.code());assertEquals(120,limited403.retryAfterSeconds());
        assertEquals(UNAVAILABLE,Cloud115Download.status(500,HttpHeaders.of(Map.of(),(a,b)->true)).code());
    }

    @Test void http403And405WithoutRateLimitEvidenceNeverTriggerCooldownOrAutoRetry(){
        var calls=new AtomicInteger();
        var clock=java.time.Clock.fixed(java.time.Instant.parse("2026-11-25T10:00:00Z"),java.time.ZoneOffset.UTC);
        var requests=new AccountRequests(clock,Duration.ZERO);
        var client=new Cloud115Client((m,u,h,b)->{calls.incrementAndGet();return new Cloud115Client.Reply(403,Map.of(),"<html>Forbidden</html>".getBytes(StandardCharsets.UTF_8));});
        var runtime=new Cloud115Runtime(client,requests);
        var rejected=assertThrows(StorageProviderException.class,()->runtime.read(COOKIE,()->client.json("https://webapi.115.com/files","GET",Map.of(),COOKIE)));
        assertEquals(SERVICE_REJECTED,rejected.code());
        assertTrue(rejected.getMessage().contains("HTTP 403"));
        assertFalse(rejected.getMessage().contains("Forbidden"),"不得透出原始服务报文");
        assertEquals(1,calls.get(),"403 服务拒绝不得触发读重试（不调高频率）");
        assertFalse(requests.cooling("12345"),"无证据的 403 不得误触发账号冷却");

        // 405 无 Retry-After 同样归 SERVICE_REJECTED 且不冷却
        var rejected405=assertThrows(StorageProviderException.class,()->Cloud115Client.checked(new Cloud115Client.Reply(405,Map.of(),new byte[0])));
        assertEquals(SERVICE_REJECTED,rejected405.code());
        assertTrue(rejected405.getMessage().contains("HTTP 405"));

        // 403 携带明确 Retry-After 或 115 业务限频码 911 → 归 RATE_LIMITED 并触发冷却
        var withRetry=assertThrows(StorageProviderException.class,()->Cloud115Client.checked(new Cloud115Client.Reply(403,Map.of("Retry-After",List.of("75")),new byte[0])));
        assertEquals(RATE_LIMITED,withRetry.code());assertEquals(75,withRetry.retryAfterSeconds());
        var withErrno911=assertThrows(StorageProviderException.class,()->Cloud115Client.checked(new Cloud115Client.Reply(403,Map.of(),"{\"state\":false,\"errno\":911}".getBytes(StandardCharsets.UTF_8))));
        assertEquals(RATE_LIMITED,withErrno911.code());
        var withErrno99=assertThrows(StorageProviderException.class,()->Cloud115Client.checked(new Cloud115Client.Reply(403,Map.of(),"{\"state\":false,\"errno\":99}".getBytes(StandardCharsets.UTF_8))));
        assertEquals(AUTH_REQUIRED,withErrno99.code());
    }

    @Test void datesAndMalformedRetryAfterDoNotLoseRateLimitClassification(){
        var future=java.time.ZonedDateTime.now(java.time.ZoneOffset.UTC).plusMinutes(2);
        var date=java.time.format.DateTimeFormatter.RFC_1123_DATE_TIME.format(future);
        var limited=Cloud115Download.status(429,HttpHeaders.of(Map.of("Retry-After",List.of(date)),(a,b)->true));
        assertEquals(RATE_LIMITED,limited.code());
        assertTrue(limited.retryAfterSeconds() >= 110);
        assertEquals(RATE_LIMITED,Cloud115Download.status(429,HttpHeaders.of(Map.of("Retry-After",List.of("invalid")),(a,b)->true)).code());
    }

    @Test void reportedWaitMatchesEnforcedAccountCooldown(){
        var clock=java.time.Clock.fixed(java.time.Instant.parse("2026-11-24T00:00:00Z"),java.time.ZoneOffset.UTC);
        var requests=new AccountRequests(clock,Duration.ZERO);
        var initial=assertThrows(StorageProviderException.class,()->requests.request("fixture",()->{
            throw new StorageProviderException(RATE_LIMITED,15);
        }));
        var repeated=assertThrows(StorageProviderException.class,()->requests.request("fixture",()->"unexpected"));
        assertEquals(60,initial.retryAfterSeconds());
        assertEquals(initial.retryAfterSeconds(),repeated.retryAfterSeconds());
    }

    /** 已分类为暂时失败（连接失败/确认读取超时）的 CDN 下载在既有账号节流下重试一次；
     *  下载票 30 秒缓存内复用，不重复取票；限频与内容冲突不重试。 */
    @Test void transientCdnFailureRetriesOnceWithoutRefetchingTheTicket() throws java.io.IOException{
        for(StorageProviderException transientFailure:List.of(
                StorageProviderException.confirmedTimeout("下载数据传输超时"),
                StorageProviderException.connectionUnavailable(StorageProviderException.ConnectionFailure.CONNECT_FAILED))){
            var api=new Cloud115StorageTest.Fake();
            var downloads=new AtomicInteger();
            var adapter=new Cloud115Storage(new Cloud115Runtime(new Cloud115Client(api),new AccountRequests(java.time.Clock.systemUTC(),Duration.ZERO)),
                    (uri,cookie,path,size,access)->{
                        if(downloads.incrementAndGet()==1)throw transientFailure;
                        try{Files.write(path,TEXT);}catch(java.io.IOException e){throw new java.io.UncheckedIOException(e);}
                    }).createAdapter(services());
            var node=new NodeFixture();
            var file=adapter.listFiles(node,"/").get(0);
            assertArrayEquals(TEXT,Files.readAllBytes(adapter.downloadToSandbox(node,file,"retry")),transientFailure.getMessage());
            assertEquals(2,downloads.get(),"已分类暂时失败恰好重试一次");
            assertEquals(1,api.links,"下载票缓存复用，不重复取票");
        }
    }

    @Test void rateLimitAndConflictNeverRetryTheCdnTransfer() throws java.io.IOException{
        for(StorageProviderException failure:List.of(new StorageProviderException(RATE_LIMITED,30),new StorageProviderException(CONFLICT))){
            var api=new Cloud115StorageTest.Fake();
            var downloads=new AtomicInteger();
            var adapter=new Cloud115Storage(new Cloud115Runtime(new Cloud115Client(api),new AccountRequests(java.time.Clock.systemUTC(),Duration.ZERO)),
                    (uri,cookie,path,size,access)->{downloads.incrementAndGet();throw failure;}).createAdapter(services());
            var node=new NodeFixture();
            var file=adapter.listFiles(node,"/").get(0);
            assertThrows(StorageProviderException.class,()->adapter.downloadToSandbox(node,file,"no-retry"));
            assertEquals(1,downloads.get(),"限频/冲突不自动重试，走既有冷却与裁决路径");
        }
    }

    /** 提供方侧实时核对：verifyContent 按地址解析出确切对象并实时读取其大小与 SHA-1，
     *  与同一份本地输入逐字节核对，替代上传后的全量回读；凭据绝无输入缓存。 */
    @Test void verifyContentComparesTheObjectsLiveDigestAgainstTheSameInput() throws java.io.IOException{
        var api=new Cloud115StorageTest.Fake();
        var detailsBefore=api.details;
        var adapter=new Cloud115Storage(new Cloud115Runtime(new Cloud115Client(api),new AccountRequests(java.time.Clock.systemUTC(),Duration.ZERO)),
                (uri,cookie,path,size,access)->{}).createAdapter(services());
        var node=new NodeFixture();
        var file=adapter.listFiles(node,"/").get(0);
        var input=Files.write(Files.createTempFile(root,"verify-",".tmp"),TEXT);
        assertTrue(adapter.verifyContent(node,file.getRemotePath(),input).orElseThrow(),"对象实时凭据与同一份输入一致");
        assertTrue(api.details>detailsBefore,"凭据来自 get_info 实时读取，不是列表缓存");
        var altered=Files.write(Files.createTempFile(root,"verify-",".tmp"),"不同内容".getBytes(StandardCharsets.UTF_8));
        assertFalse(adapter.verifyContent(node,file.getRemotePath(),altered).orElseThrow(),"核对不一致时如实返回 false");
        assertEquals(NOT_FOUND,assertThrows(StorageProviderException.class,()->adapter.verifyContent(node,"/404",input)).code());
    }

    private static String sha(){try{return HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-1").digest(TEXT));}catch(Exception e){throw new IllegalStateException(e);}}

    private com.unifiedmedia.cms.storage.spi.StoragePluginServices services(){
        var files=new com.unifiedmedia.cms.pipeline.spi.TemporaryFileService(){
            public Path createStagingFile(){try{return Files.createTempFile(root,"stage-",".tmp");}catch(Exception e){throw new IllegalStateException();}}
            public Path createWorkspaceFile(java.util.UUID id,String name){return createStagingFile();}
            public CleanupResult releaseFile(Path path){try{Files.deleteIfExists(path);return new CleanupResult(1,0,0);}catch(Exception e){return new CleanupResult(0,1,0);}}
            public CleanupResult releaseWorkspace(java.util.UUID id){return new CleanupResult(0,0,0);}};
        var cache=new com.unifiedmedia.cms.pipeline.spi.FileContentCache(){
            java.util.Map<String,Path> contents=new java.util.HashMap<>();
            public boolean isEnabled(){return true;}
            public Path acquire(ContentIdentity identity,ContentLoader loader){return contents.computeIfAbsent(identity.opaqueKey(),key->{Path file=files.createStagingFile();try{loader.writeTo(file);return file;}catch(Exception e){files.releaseFile(file);if(e instanceof RuntimeException r)throw r;throw new IllegalStateException(e);}});}};
        return new com.unifiedmedia.cms.storage.spi.StoragePluginServices(v->java.util.Optional.of(new com.unifiedmedia.cms.pipeline.spi.PipelineResolvedSecret(){
            byte[] bytes=COOKIE.getBytes(StandardCharsets.UTF_8);
            public byte[] copyBytes(){return bytes.clone();}public boolean isClosed(){return bytes==null;}public void close(){if(bytes!=null)Arrays.fill(bytes,(byte)0);bytes=null;}}),files,cache);
    }

    private static final class NodeFixture implements com.unifiedmedia.cms.pipeline.core.StorageConnection {
        private final java.util.UUID id=java.util.UUID.randomUUID();
        /** getId 必须每次返回同一稳定值：VfsFile.storageNodeId 一致性校验依赖它。 */
        public java.util.UUID getId(){return id;}public String getName(){return "115测试";}
        public String getProviderType(){return "CLOUD115";}public Boolean getIsReadonly(){return true;}public Boolean getIsMaintaining(){return false;}
        public String getConnectionConfig(){return "***";}
        public java.util.Map<String,Object> getConfig(){return java.util.Map.of("accountId","12345","cookie",COOKIE);}
    }
}
