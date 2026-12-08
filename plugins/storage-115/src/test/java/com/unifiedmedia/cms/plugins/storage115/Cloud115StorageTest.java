package com.unifiedmedia.cms.plugins.storage115;

import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;
import com.unifiedmedia.cms.pipeline.core.*;
import com.unifiedmedia.cms.pipeline.spi.*;
import com.unifiedmedia.cms.storage.spi.*;
import java.time.*;
import java.nio.file.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;
import static org.junit.jupiter.api.Assertions.*;
import static com.unifiedmedia.cms.storage.spi.StorageProviderException.Code.*;

class Cloud115StorageTest {
    static final String COOKIE="UID=12345_A1_fixture; CID=fixture; SEID=fixture";
    static final byte[] TEXT="第一章\n115插件测试正文。".getBytes(StandardCharsets.UTF_8);
    static String sha(){try{return HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-1").digest(TEXT));}catch(Exception e){throw new IllegalStateException(e);}}
    @TempDir Path root;
    static final class Fake implements Cloud115Client.Transport {
        int pages,details,links,qrStatus,quotas;boolean incomplete,wrongParent,changed,invalidAuth,limited;String downloadCookie="";
        public synchronized Cloud115Client.Reply send(String method,java.net.URI uri,Map<String,String> headers,String body){
            if(limited)return new Cloud115Client.Reply(429,Map.of(),new byte[0]);
            if(invalidAuth)return reply(Map.of("state",false,"errno",99));
            if(uri.getPath().equals("/files/index_info")){quotas++;return reply(Map.of("state",true,"data",Map.of("space_info",Map.of("all_total",Map.of("size",1000),"all_use",Map.of("size",200),"all_remain",Map.of("size",800)))));}
            String path=uri.getPath();Map<String,String> query=new HashMap<>();if(uri.getRawQuery()!=null)for(String item:uri.getRawQuery().split("&")){var pair=item.split("=",2);query.put(pair[0],pair.length>1?pair[1]:"");}
            if(path.endsWith("/token/"))return reply(Map.of("state",true,"data",Map.of("uid","fixture-qrcode-123","time","1234","sign","fixture")));
            if(path.endsWith("/qrcode"))return new Cloud115Client.Reply(200,Map.of(),Base64.getDecoder().decode("iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAQAAAC1HAwCAAAAC0lEQVR42mP8/x8AAwMCAO+a8h8AAAAASUVORK5CYII="));
            if(path.equals("/get/status/"))return reply(Map.of("state",true,"data",Map.of("status",qrStatus)));
            if(path.endsWith("/login/qrcode/"))return reply(Map.of("state",true,"data",Map.of("cookie",Map.of("UID","12345_A1_fixture","CID","fixture","SEID","fixture"))));
            if(path.equals("/files")){
                pages++;int offset=Integer.parseInt(query.getOrDefault("offset","0"));
                var rows=offset==0?List.of(row("101"),row("102")):incomplete?List.of():List.of(row("103"));
                if(query.get("limit").equals("1"))rows=List.of(row("101"));
                return reply(Map.of("state",true,"count",3,"offset",offset,"path",List.of(Map.of("cid",wrongParent?"999":"0")),"data",rows));
            }
            if(path.equals("/files/get_info")){details++;String fid=query.get("file_id");if(!Set.of("101","102","103").contains(fid))return reply(Map.of("state",false,"errno",20018));return reply(Map.of("state",true,"data",List.of(Map.of("file_id",fid,"file_name",changed?"已改名.txt":"测试小说.txt","file_size",TEXT.length,"sha1",sha(),"parent_id","0","pick_code","fixturepick"))));}
            if(path.equals("/files/download")){links++;var response=reply(Map.of("state",true,"file_url","https://download.115.com/fixture?signature=fixture"));return new Cloud115Client.Reply(200,Map.of("Set-Cookie",List.of(downloadCookie+"; Path=/","SEID=must-not-forward; Path=/")),response.body());}
            throw new AssertionError("Unexpected controlled endpoint");
        }
        static Map<String,Object> row(String id){return Map.of("fid",id,"cid","0","n","测试小说.txt","s",TEXT.length,"sha",sha(),"pc","fixturepick","t",123456);}
        static Cloud115Client.Reply reply(Object value){try{return new Cloud115Client.Reply(200,Map.of(),Cloud115Client.JSON.writeValueAsBytes(value));}catch(Exception e){throw new IllegalStateException(e);}}
    }
    record Node(UUID id,Map<String,Object> config) implements StorageConnection {
        public UUID getId(){return id;}public String getName(){return "115测试";}public String getProviderType(){return "CLOUD115";}public Boolean getIsReadonly(){return true;}public Boolean getIsMaintaining(){return false;}public String getConnectionConfig(){return "***";}public Map<String,Object> getConfig(){return config;}
    }
    private static PipelineResolvedSecret secret(String value){return new PipelineResolvedSecret(){byte[] bytes=value.getBytes(StandardCharsets.UTF_8);public byte[] copyBytes(){return bytes.clone();}public boolean isClosed(){return bytes==null;}public void close(){if(bytes!=null)Arrays.fill(bytes,(byte)0);bytes=null;}};}
    StoragePluginServices services(){return services(new AtomicInteger(),false);}
    /** 计数版宿主临时文件服务：FIX-01 复核五轮组4用——统计受限下载实际建立的
     * 登记暂存副本数，并可注入「清理未完全成功」以验证欠账上报。既有用例经
     * services() 走零行为差异默认，不受影响。 */
    StoragePluginServices services(AtomicInteger stagingCreated,boolean releaseFails){
        var files=new TemporaryFileService(){public Path createStagingFile(){stagingCreated.incrementAndGet();try{return Files.createTempFile(root,"stage-",".tmp");}catch(Exception e){throw new IllegalStateException();}}public Path createWorkspaceFile(UUID id,String name){return createStagingFile();}public CleanupResult releaseFile(Path path){if(releaseFails)return new CleanupResult(0,1,0);try{Files.deleteIfExists(path);return new CleanupResult(1,0,0);}catch(Exception e){return new CleanupResult(0,1,0);}}public CleanupResult releaseWorkspace(UUID id){return new CleanupResult(0,0,0);}};
        var cache=new FileContentCache(){Map<String,Path> contents=new HashMap<>();public boolean isEnabled(){return true;}public Path acquire(ContentIdentity identity,ContentLoader loader){return contents.computeIfAbsent(identity.opaqueKey(),key->{Path file=files.createStagingFile();try{loader.writeTo(file);return file;}catch(Exception e){files.releaseFile(file);if(e instanceof RuntimeException r)throw r;throw new IllegalStateException(e);}});}};
        return new StoragePluginServices(v->Optional.of(secret((String)v)),files,cache);
    }
    Cloud115Runtime runtime(Fake api){return new Cloud115Runtime(new Cloud115Client(api),new AccountRequests(Clock.systemUTC(),Duration.ZERO));}
    static Node node(){return new Node(UUID.randomUUID(),Map.of("accountId","12345","cookie",COOKIE));}

    @Test
    void savedRateLimitWakesAQueuedRequestWithoutAnotherProviderRequest() throws Exception {
        var client = new Cloud115Client((method, uri, headers, body) -> fail("Applying a policy needs no HTTP"));
        var runtime = new Cloud115Runtime(client, new AccountRequests(Clock.systemUTC(), Duration.ZERO));
        var adapter = new Cloud115Storage(runtime, (uri, cookie, file, size, access) -> {}).createAdapter(services());
        UUID id = UUID.randomUUID();
        Map<String, Object> oldConfig = Map.of("accountId", "12345",
                StorageRequestRateLimit.MODE, StorageRequestRateLimit.FIXED,
                StorageRequestRateLimit.SPACING, 30_000, StorageRequestRateLimit.REVISION, 1L);
        runtime.withNode(id, oldConfig, () -> runtime.call(COOKIE, () -> "first"));

        var pool = Executors.newSingleThreadExecutor();
        try {
            var started = new CountDownLatch(1);
            var queued = pool.submit(() -> runtime.withNode(id, oldConfig, () -> {
                started.countDown();
                return runtime.call(COOKIE, () -> "released");
            }));
            assertTrue(started.await(2, TimeUnit.SECONDS));
            assertThrows(TimeoutException.class, () -> queued.get(100, TimeUnit.MILLISECONDS));

            adapter.applyRequestRateLimit(new Node(id, Map.of("accountId", "12345",
                    StorageRequestRateLimit.MODE, StorageRequestRateLimit.FIXED,
                    StorageRequestRateLimit.SPACING, 1, StorageRequestRateLimit.REVISION, 2L)));
            assertEquals("released", queued.get(2, TimeUnit.SECONDS));
        } finally {
            pool.shutdownNow();
        }
    }

    @Test void deletesOnlyTheSameEmptyDirectoryAfterRefreshingItsChildren() {
        var files = new AtomicInteger(1);
        var deletes = new AtomicInteger();
        var client = new Cloud115Client((method, uri, headers, body) -> {
            if (uri.getPath().equals("/rb/delete")) {
                assertTrue(body.contains("fid=701"));
                deletes.incrementAndGet();
                return Fake.reply(Map.of("state", true));
            }
            assertEquals("/files", uri.getPath());
            boolean children = uri.getRawQuery().contains("cid=701");
            var rows = children ? (files.get() > 0 ? List.of(Map.of("fid", "801", "cid", "701", "n", "新文件.txt")) : List.of())
                    : List.of(Map.of("cid", "701", "pid", "0", "n", "作品目录"));
            return Fake.reply(Map.of("state", true, "count", rows.size(), "offset", 0,
                    "path", List.of(Map.of("cid", children ? "701" : "0")), "data", rows));
        });
        var runtime = new Cloud115Runtime(client, new AccountRequests(Clock.systemUTC(), Duration.ZERO));
        var adapter = new Cloud115Storage(runtime, (uri, cookie, file, size, access) -> {}).createAdapter(services());
        var node = node();
        String identity = adapter.emptyDirectoryIdentity(node, "/701").orElseThrow();
        assertFalse(adapter.deleteEmptyDirectory(node, "/701", identity));
        files.set(0);
        assertFalse(adapter.deleteEmptyDirectory(node, "/701", "different"));
        assertEquals(0, deletes.get());
        assertTrue(adapter.deleteEmptyDirectory(node, "/701", identity));
        assertEquals(1, deletes.get());
    }
    @Test void onlyConnectionEstablishmentFailuresCarryConnectionEvidence(){
        var expected=new LinkedHashMap<Throwable,StorageProviderException.ConnectionFailure>();
        expected.put(new java.net.UnknownHostException("fixture.invalid"),StorageProviderException.ConnectionFailure.DNS_FAILURE);
        expected.put(new java.nio.channels.UnresolvedAddressException(),StorageProviderException.ConnectionFailure.DNS_FAILURE);
        expected.put(new java.net.ConnectException("connection refused"),StorageProviderException.ConnectionFailure.CONNECT_FAILED);
        expected.put(new java.net.http.HttpConnectTimeoutException("connect timeout"),StorageProviderException.ConnectionFailure.CONNECT_TIMEOUT);
        var dnsWrappedByConnect=new java.net.ConnectException();dnsWrappedByConnect.initCause(new java.nio.channels.UnresolvedAddressException());
        expected.put(new java.io.IOException("async wrapper",dnsWrappedByConnect),StorageProviderException.ConnectionFailure.DNS_FAILURE);
        for(var entry:expected.entrySet()){
            var failure=Cloud115Client.transportFailure(entry.getKey());
            assertEquals(UNAVAILABLE,failure.code());assertEquals(entry.getValue(),failure.connectionFailure());
            assertEquals("UNAVAILABLE",failure.getMessage());assertNull(failure.getCause());
        }
        for(Throwable ordinary:List.of(new java.net.http.HttpTimeoutException("read timeout"),new java.net.SocketTimeoutException("read timeout"),
                new java.net.SocketException("Connection reset"),new java.io.EOFException(),new java.util.concurrent.TimeoutException(),new java.io.IOException())){
            assertEquals(StorageProviderException.ConnectionFailure.NONE,Cloud115Client.transportFailure(ordinary).connectionFailure());
        }
        var known=new StorageProviderException(RATE_LIMITED,120);
        assertSame(known,Cloud115Client.transportFailure(known));
    }
    @Test void realHttpClientReportsClosedLoopbackPortAsConnectionFailure()throws Exception{
        int port;
        try(var listener=new java.net.ServerSocket(0,1,java.net.InetAddress.getByName("127.0.0.1"))){port=listener.getLocalPort();}
        var error=assertThrows(StorageProviderException.class,()->new Cloud115Client.Network().send("GET",java.net.URI.create("http://127.0.0.1:"+port+"/controlled-fixture"),Map.of(),null));
        assertEquals(UNAVAILABLE,error.code());assertEquals(StorageProviderException.ConnectionFailure.CONNECT_FAILED,error.connectionFailure());
    }
    @Test void explicitConnectionFailureDoesNotRetryAReadButOrdinaryUnavailableStillDoes(){
        for(var reason:List.of(StorageProviderException.ConnectionFailure.DNS_FAILURE,StorageProviderException.ConnectionFailure.CONNECT_FAILED,StorageProviderException.ConnectionFailure.CONNECT_TIMEOUT)){
            var calls=new AtomicInteger();var expected=StorageProviderException.connectionUnavailable(reason);
            var runtime=new Cloud115Runtime(new Cloud115Client((m,u,h,b)->{calls.incrementAndGet();throw expected;}),new AccountRequests(Clock.systemUTC(),Duration.ZERO));
            assertSame(expected,assertThrows(StorageProviderException.class,()->runtime.list(COOKIE,"0")));
            assertEquals(1,calls.get());
        }
    }
    @Test void completePaginationCachesAndSameNamesKeepDistinctStableIds(){
        var api=new Fake();var runtime=runtime(api);var plugin=new Cloud115Storage(runtime,(u,c,p,s,a)->{});var adapter=plugin.createAdapter(services());var node=node();
        var files=adapter.listFiles(node,"/");assertEquals(List.of("/101","/102","/103"),files.stream().map(VfsFile::getRemotePath).toList());assertEquals(2,api.pages);
        assertEquals(3,adapter.listFiles(node,"/").size());assertEquals(2,api.pages);
        adapter.refreshDirectory(node,"/");assertEquals(3,adapter.listFiles(node,"/").size());assertEquals(4,api.pages);
        assertTrue(plugin.definition().capabilities().containsAll(Set.of(StorageProviderDefinition.Capability.WRITE,StorageProviderDefinition.Capability.DELETE,StorageProviderDefinition.Capability.RENAME)));
    }
    @Test void sourcePrecheckKeepsDirectoryAndQuotaCachesButAlwaysChecksFreshFileIdentity(){
        var api=new Fake();var adapter=new Cloud115Storage(runtime(api),(u,c,p,s,a)->{}).createAdapter(services());var node=node();
        adapter.listFiles(node,"/");adapter.getStorageMetrics(node);int pages=api.pages;
        var first=adapter.sourceRevision(node,"/101");assertTrue(api.pages>pages);pages=api.pages;
        assertEquals(first,adapter.sourceRevision(node,"/101"));
        adapter.getStorageMetrics(node);assertEquals(pages,api.pages);assertEquals(1,api.quotas);assertEquals(2,api.details);
        api.changed=true;assertEquals(CONFLICT,assertThrows(StorageProviderException.class,()->adapter.sourceRevision(node,"/101")).code());
        assertEquals(3,api.details);api.changed=false;adapter.listFiles(node,"/");assertTrue(api.pages>pages);
    }
    @Test void partialPageIsNeverCachedAsComplete(){var api=new Fake();api.incomplete=true;var runtime=runtime(api);assertThrows(StorageProviderException.class,()->runtime.list(COOKIE,"0"));api.incomplete=false;assertEquals(3,runtime.list(COOKIE,"0").size());assertEquals(4,api.pages);}
    @Test void transientReadRetriesOnceButAuthAndRateLimitsDoNot(){
        var calls=new AtomicInteger();var api=new Fake();
        Cloud115Client.Transport transport=(m,u,h,b)->{if(calls.incrementAndGet()==1)throw new StorageProviderException(UNAVAILABLE);return api.send(m,u,h,b);};
        var runtime=new Cloud115Runtime(new Cloud115Client(transport),new AccountRequests(Clock.systemUTC(),Duration.ZERO));
        assertEquals(3,runtime.list(COOKIE,"0").size());assertEquals(3,calls.get());
        for(var code:List.of(AUTH_REQUIRED,RATE_LIMITED,UNAVAILABLE)){
            var count=new AtomicInteger();var failing=new Cloud115Runtime(new Cloud115Client((m,u,h,b)->{count.incrementAndGet();throw new StorageProviderException(code);}),new AccountRequests(Clock.systemUTC(),Duration.ZERO));
            assertEquals(code,assertThrows(StorageProviderException.class,()->failing.list(COOKIE,"0")).code());assertEquals(code==UNAVAILABLE?2:1,count.get());
        }
    }
    @Test void browsingGrowingDirectoryDeduplicatesButDoesNotRelaxStrictListing(){
        var calls=new AtomicInteger();
        Cloud115Client.Transport transport=(method,uri,headers,body)->{
            calls.incrementAndGet();int offset=Integer.parseInt(Arrays.stream(uri.getQuery().split("&")).filter(v->v.startsWith("offset=")).findFirst().orElseThrow().substring(7));
            int[] ids=offset==0?new int[]{1,2}:new int[]{2,3};
            var data=Arrays.stream(ids).mapToObj(id->Map.of("fid",String.valueOf(id),"cid","0","n","file"+id,"s",1)).toList();
            return Fake.reply(Map.of("state",true,"count",offset==0?3:4,"offset",offset,"path",List.of(),"data",data));
        };
        var runtime=new Cloud115Runtime(new Cloud115Client(transport),new AccountRequests(Clock.systemUTC(),Duration.ZERO));
        var adapter=new Cloud115Storage(runtime,(u,c,p,s,a)->{}).createAdapter(services());
        assertEquals(List.of("/1","/2","/3"),adapter.listFiles(node(),"/").stream().map(VfsFile::getRemotePath).toList());
        assertEquals(2,calls.get());assertEquals(3,adapter.listFiles(node(),"/").size());assertEquals(2,calls.get());
        assertEquals(CONFLICT,assertThrows(StorageProviderException.class,()->runtime.list(COOKIE,"0")).code());assertEquals(4,calls.get());
        assertEquals(CONFLICT,assertThrows(StorageProviderException.class,()->runtime.list(COOKIE,"0",true)).code());assertEquals(6,calls.get());
    }
    @Test void browsingNestedPathsUsesLiveParentsButSourceChecksStayStrict(){
        Cloud115Client.Transport transport=(method,uri,headers,body)->{
            var query=new HashMap<String,String>();for(var field:uri.getQuery().split("&")){var pair=field.split("=",2);query.put(pair[0],pair[1]);}
            String cid=query.get("cid");int offset=Integer.parseInt(query.get("offset"));
            List<Map<String,Object>> data;int count;
            if(cid.equals("0")){count=1;data=List.of(Map.of("cid","55","pid","0","n","parent"));}
            else if(cid.equals("55")){
                count=offset==0?3:4;data=offset==0?List.of(Map.of("cid","99","pid","55","n","child"),Map.of("fid","1","cid","55","n","one","s",1))
                    :List.of(Map.of("fid","1","cid","55","n","one","s",1),Map.of("fid","2","cid","55","n","two","s",1));
            }else{count=0;data=List.of();}
            return Fake.reply(Map.of("state",true,"count",count,"offset",offset,"path",List.of(Map.of("cid",cid)),"data",data));
        };
        var runtime=new Cloud115Runtime(new Cloud115Client(transport),new AccountRequests(Clock.systemUTC(),Duration.ZERO));
        var adapter=new Cloud115Storage(runtime,(u,c,p,s,a)->{}).createAdapter(services());
        assertTrue(adapter.listFiles(node(),"/55/99").isEmpty());
        assertEquals(List.of("parent","child"),adapter.directoryBreadcrumbs(node(),"/55/99").stream().map(StorageAdapter.DirectoryBreadcrumb::name).toList());
        assertEquals(CONFLICT,assertThrows(StorageProviderException.class,()->adapter.sourceRevision(node(),"/55/1")).code());
    }
    @Test void browsingNeverReturnsAPartialListWhenPaginationFailsOrExceedsItsBound(){
        var api=new Fake();api.incomplete=true;var runtime=runtime(api);
        var adapter=new Cloud115Storage(runtime,(u,c,p,s,a)->{}).createAdapter(services());
        assertThrows(StorageProviderException.class,()->adapter.listFiles(node(),"/"));api.incomplete=false;
        assertEquals(3,adapter.listFiles(node(),"/").size());assertEquals(4,api.pages);
        var calls=new AtomicInteger();
        var endless=new Cloud115Runtime(new Cloud115Client((m,u,h,b)->{
            int offset=calls.getAndIncrement();return Fake.reply(Map.of("state",true,"count",1000,"offset",offset,"path",List.of(),"data",List.of(Map.of("fid",String.valueOf(offset+1),"cid","0","n","file","s",1))));
        }),new AccountRequests(Clock.systemUTC(),Duration.ZERO));
        var bounded=new Cloud115Storage(endless,(u,c,p,s,a)->{}).createAdapter(services());
        assertEquals(CONFLICT,assertThrows(StorageProviderException.class,()->bounded.listFiles(node(),"/")).code());assertEquals(100,calls.get());
    }
    @Test void largerPagesStillReadTheLastPageAndNeverTruncateTheDirectory(){
        var calls=new AtomicInteger();
        Cloud115Client.Transport transport=(method,uri,headers,body)->{
            var query=new HashMap<String,String>();for(var field:uri.getRawQuery().split("&")){var pair=field.split("=",2);query.put(pair[0],pair[1]);}
            int offset=Integer.parseInt(query.get("offset")),limit=Integer.parseInt(query.get("limit"));assertEquals(1150,limit);calls.incrementAndGet();
            var rows=java.util.stream.IntStream.range(offset,Math.min(offset+limit,1151)).mapToObj(i->Map.of("fid",Integer.toString(i+1),"cid","0","n","file"+i+".txt","s",1,"sha","A".repeat(40),"pc","fixturepick","t",0)).toList();
            return Fake.reply(Map.of("state",true,"count",1151,"offset",offset,"path",List.of(Map.of("cid","0")),"data",rows));
        };
        var runtime=new Cloud115Runtime(new Cloud115Client(transport),new AccountRequests(Clock.systemUTC(),Duration.ZERO));
        var rows=runtime.list(COOKIE,"0");assertEquals(1151,rows.size());assertEquals("1151",rows.get(1150).id());assertEquals(2,calls.get());
    }
    @Test void silentRootFallbackIsRejected(){var api=new Fake();api.wrongParent=true;var failure=assertThrows(StorageProviderException.class,()->runtime(api).list(COOKIE,"55"));assertEquals(NOT_FOUND,failure.code());}
    @Test void hugeDirectorySamplesFirstPageAndReportsCountWithoutPaging(){
        var calls=new AtomicInteger();
        var runtime=new Cloud115Runtime(new Cloud115Client((m,u,h,b)->{
            calls.incrementAndGet();
            return Fake.reply(Map.of("state",true,"count",57342,"offset",0,"path",List.of(Map.of("cid","0")),"data",List.of(Map.of("fid","1","cid","0","n","小说.txt","s",1,"sha","A".repeat(40),"pc","fixturepick","t",0))));
        }),new AccountRequests(Clock.systemUTC(),Duration.ZERO));
        var adapter=new Cloud115Storage(runtime,(u,c,p,s,a)->{}).createAdapter(services());
        var sample=adapter.listFiles(node(),"/",50L);
        assertEquals(1,sample.entries().size(),"超预算只取第一页前缀样本");
        assertEquals(57342L,sample.exactCount(),"count 第一页免费可得，必须如实报准数");
        assertTrue(sample.truncated(),"超预算必须如实标记未列全");
        assertEquals(1,calls.get(),"超预算必须在第一页即停，不得继续翻页");
    }
    @Test void samplingBoundaryIsCompleteAtLimitSampledJustAboveAndInvalidBeyondHundredThousand(){
        for(long count:new long[]{10_000L,10_001L,100_001L}){
            var calls=new AtomicInteger();
            Cloud115Client.Transport transport=(method,uri,headers,body)->{
                var query=new HashMap<String,String>();for(var field:uri.getRawQuery().split("&")){var pair=field.split("=",2);query.put(pair[0],pair[1]);}
                int offset=Integer.parseInt(query.get("offset")),limit=Integer.parseInt(query.get("limit"));calls.incrementAndGet();
                var rows=java.util.stream.IntStream.range(offset,Math.min(offset+limit,(int)Math.min(count,100_000L))).mapToObj(i->Map.of("fid",Integer.toString(i+1),"cid","0","n","小说"+i+".txt","s",1,"sha","A".repeat(40),"pc","fixturepick","t",0)).toList();
                return Fake.reply(Map.of("state",true,"count",count,"offset",offset,"path",List.of(Map.of("cid","0")),"data",rows));
            };
            var runtime=new Cloud115Runtime(new Cloud115Client(transport),new AccountRequests(Clock.systemUTC(),Duration.ZERO));
            if(count==10_000L){
                var complete=runtime.browse(COOKIE,"0",10_000L);
                assertEquals(10_000,complete.entries().size());
                assertFalse(complete.truncated(),"恰好等于预算仍逐页拉完");
                assertEquals(9,calls.get(),"恰好等于预算仍逐页拉完: "+calls.get());
            }else if(count==10_001L){
                var sample=runtime.browse(COOKIE,"0",10_000L);
                assertTrue(sample.truncated(),"超预算立即采样返回");
                assertEquals(count,sample.total(),"超预算仍如实报出实际总数");
                assertEquals(1,calls.get());
            }else{
                var failure=assertThrows(StorageProviderException.class,()->runtime.browse(COOKIE,"0",10_000L));
                assertEquals(INVALID_RESPONSE,failure.code(),"超十万的异常响应仍按无效数据拒绝");
            }
        }
    }
    @Test void sourceContentIsCachedButRemoteIdentityIsRecheckedBeforeReuse(){
        var api=new Fake();var downloads=new AtomicInteger();var plugin=new Cloud115Storage(runtime(api),(u,c,p,s,a)->{downloads.incrementAndGet();try{Files.write(p,TEXT);}catch(Exception e){throw new IllegalStateException();}});var adapter=plugin.createAdapter(services());var node=node();var file=adapter.listFiles(node,"/").get(0);
        Path first=adapter.downloadToSandbox(node,file,"first"),second=adapter.downloadToSandbox(node,file,"second");assertEquals(first,second);assertEquals(1,downloads.get());assertEquals(2,api.details);assertEquals(1,api.links);
        api.changed=true;assertEquals(CONFLICT,assertThrows(StorageProviderException.class,()->adapter.downloadToSandbox(node,file,"changed")).code());assertEquals(1,downloads.get());
    }
    @Test void failedAuthorizationCannotBeHiddenByCachedDirectory(){var api=new Fake();var runtime=runtime(api);assertEquals(3,runtime.list(COOKIE,"0").size());api.invalidAuth=true;assertEquals(AUTH_REQUIRED,assertThrows(StorageProviderException.class,()->runtime.verify(COOKIE)).code());assertEquals(AUTH_REQUIRED,assertThrows(StorageProviderException.class,()->runtime.list(COOKIE,"0")).code());}
    @Test void accountMismatchAndForeignNodesFailBeforeNetwork(){var api=new Fake();var adapter=new Cloud115Storage(runtime(api),(u,c,p,s,a)->{}).createAdapter(services());var node=new Node(UUID.randomUUID(),Map.of("accountId","777","cookie",COOKIE));assertEquals(AUTH_REQUIRED,assertThrows(StorageProviderException.class,()->adapter.listFiles(node,"/")).code());assertEquals(0,api.pages);}
    @Test void cookieAndQrLoginReturnCredentialsOnlyInPrivateResult(){
        var api=new Fake();var runtime=runtime(api);var login=new Cloud115Login(runtime,"cookie",COOKIE.toCharArray());assertEquals(StorageLoginFlow.State.AUTHORIZED,login.poll().state());try(var result=login.credentials()){assertEquals("12345",result.ordinary().get("accountId"));assertFalse(result.toString().contains("SEID"));}login.close();assertThrows(StorageProviderException.class,login::credentials);
        var qr=new Cloud115Login(runtime,"qr",new char[0]);assertTrue(qr.poll().qrAvailable());api.qrStatus=1;assertEquals(StorageLoginFlow.State.SCANNED,qr.poll().state());api.qrStatus=2;assertEquals(StorageLoginFlow.State.AUTHORIZED,qr.poll().state());qr.close();
    }
    @Test void malformedCookiesAndUnsafeDownloadOriginsAreRejected(){
        for(String value:List.of("UID=12345_A1_x;CID=x","UID=12345_A1_x;CID=x;SEID=x\r\nInjected=x","UID=12345_A1_x;CID=x;SEID=x;CID=y"))assertThrows(StorageProviderException.class,()->Cloud115Client.cookie(value.toCharArray()));
        for(String value:List.of("https://localhost/file","https://115.com.evil.test/file","https://u:password@115.com/file","file:///tmp/a","https://115.com:8080/file"))assertThrows(StorageProviderException.class,()->Cloud115Download.checked(value));
    }
    @Test void cooldownPreventsMoreRequestsAcrossConnectionsUntilExpiry(){
        var now=new java.util.concurrent.atomic.AtomicReference<>(Instant.parse("2026-10-28T00:00:00Z"));Clock clock=new Clock(){public java.time.ZoneId getZone(){return ZoneOffset.UTC;}public Clock withZone(java.time.ZoneId zone){return this;}public Instant instant(){return now.get();}};
        var requests=new AccountRequests(clock,Duration.ZERO);var calls=new AtomicInteger();assertThrows(StorageProviderException.class,()->requests.request("account",()->{calls.incrementAndGet();throw new StorageProviderException(RATE_LIMITED);}));
        assertThrows(StorageProviderException.class,()->requests.request("account",calls::incrementAndGet));assertEquals(1,calls.get());now.set(now.get().plusSeconds(61));assertEquals(2,requests.request("account",calls::incrementAndGet));
    }
    @Test void concurrentCacheMissesShareOneFetch()throws Exception{
        var requests=new AccountRequests();var entered=new CountDownLatch(1);var finish=new CountDownLatch(1);var calls=new AtomicInteger();var executor=Executors.newFixedThreadPool(2);
        try{java.util.function.Supplier<String> loader=()->{calls.incrementAndGet();entered.countDown();try{assertTrue(finish.await(3,TimeUnit.SECONDS));}catch(InterruptedException e){throw new IllegalStateException(e);}return "complete";};var first=executor.submit(()->requests.cached("same",Duration.ofMinutes(1),loader));assertTrue(entered.await(3,TimeUnit.SECONDS));var second=executor.submit(()->requests.cached("same",Duration.ofMinutes(1),loader));finish.countDown();assertEquals("complete",first.get(3,TimeUnit.SECONDS));assertEquals("complete",second.get(3,TimeUnit.SECONDS));assertEquals(1,calls.get());}finally{finish.countDown();executor.shutdownNow();}
    }
    @Test void downloadAccessCookieIsRetainedWithoutExposingAccountCookies(){
        var client=new Cloud115Client((m,u,h,b)->new Cloud115Client.Reply(200,Map.of("set-cookie",List.of("acw_tc=edge-fixture; Path=/; HttpOnly","SEID=do-not-forward; Path=/")),"{\"state\":true,\"file_url\":\"https://download.115.com/file\"}".getBytes(StandardCharsets.UTF_8)));
        var result=client.jsonReply("https://webapi.115.com/files/download","GET",Map.of(),COOKIE);
        assertEquals("acw_tc=edge-fixture",result.accessCookie());assertFalse(result.toString().contains("edge-fixture"));
    }
    @Test void webDownloadForwardsHashNamedTicketCookieAndReusesContent()throws Exception{
        var api=new Fake();api.downloadCookie="0123456789abcdef0123456789abcdef=fedcba9876543210fedcba9876543210";
        var downloads=new AtomicInteger();
        var adapter=new Cloud115Storage(runtime(api),(uri,cookie,path,size,access)->{
            assertEquals(api.downloadCookie,access);assertFalse(access.contains("SEID"));downloads.incrementAndGet();
            try{Files.write(path,TEXT);}catch(java.io.IOException e){throw new java.io.UncheckedIOException(e);}
        }).createAdapter(services());
        var node=node();var file=adapter.listFiles(node,"/").get(0);
        assertArrayEquals(TEXT,Files.readAllBytes(adapter.downloadToSandbox(node,file,"first")));
        assertArrayEquals(TEXT,Files.readAllBytes(adapter.downloadToSandbox(node,file,"second")));
        assertEquals(1,downloads.get());assertEquals(1,api.links);
    }
    @Test void serverCooldownAndNonzeroErrnoAreNotIgnored(){
        var client=new Cloud115Client((m,u,h,b)->new Cloud115Client.Reply(429,Map.of("Retry-After",List.of("600")),new byte[0]));
        assertEquals(600,assertThrows(StorageProviderException.class,()->client.json("https://webapi.115.com/files","GET",Map.of(),COOKIE)).retryAfterSeconds());
        var failed=new Cloud115Client((m,u,h,b)->Fake.reply(Map.of("state",false,"code",0,"errno",99)));
        assertEquals(AUTH_REQUIRED,assertThrows(StorageProviderException.class,()->failed.json("https://webapi.115.com/files","GET",Map.of(),COOKIE)).code());
    }
    @Test void boundedResponseCancelsOversizedAndAlreadyAbortedSubscriptions(){
        var cancelled=new AtomicInteger();var subscription=new java.util.concurrent.Flow.Subscription(){public void request(long n){}public void cancel(){cancelled.incrementAndGet();}};
        var body=new Cloud115Client.ByteBody();body.onSubscribe(subscription);body.onNext(List.of(java.nio.ByteBuffer.allocate(8*1024*1024+1)));
        assertEquals(1,cancelled.get());assertTrue(body.getBody().toCompletableFuture().isCompletedExceptionally());
        var late=new Cloud115Client.ByteBody();late.abort();late.onSubscribe(subscription);assertEquals(2,cancelled.get());
    }

    @Test void idleQrLongPollKeepsWaitingAndLaterScanCanComplete(){
        var api=new Fake();var idle=new java.util.concurrent.atomic.AtomicBoolean(false);
        var client=new Cloud115Client((m,u,h,b)->{if(u.getPath().equals("/get/status/")&&idle.get())throw new Cloud115Client.IdlePoll();return api.send(m,u,h,b);});
        var login=new Cloud115Login(new Cloud115Runtime(client,new AccountRequests(Clock.systemUTC(),Duration.ZERO)),"qr",new char[0]);
        assertEquals(StorageLoginFlow.State.WAITING,login.poll().state());idle.set(true);assertEquals(StorageLoginFlow.State.WAITING,login.poll().state());assertTrue(login.poll().qrAvailable());
        idle.set(false);api.qrStatus=1;assertEquals(StorageLoginFlow.State.SCANNED,login.poll().state());api.qrStatus=2;assertEquals(StorageLoginFlow.State.AUTHORIZED,login.poll().state());login.close();
    }

    @Test void pendingLongPollDoesNotBlockOtherLoginRequestsAndStillPropagatesCooldown()throws Exception{
        var requests=new AccountRequests(Clock.systemUTC(),Duration.ZERO);var entered=new CountDownLatch(1);var release=new CountDownLatch(1);var executor=Executors.newSingleThreadExecutor();
        try{
            var waiting=executor.submit(()->requests.longPoll("login",()->{entered.countDown();try{assertTrue(release.await(3,TimeUnit.SECONDS));}catch(InterruptedException e){throw new IllegalStateException(e);}throw new StorageProviderException(RATE_LIMITED,600);}));
            assertTrue(entered.await(3,TimeUnit.SECONDS));assertEquals("ready",requests.request("login",()->"ready"));release.countDown();assertThrows(ExecutionException.class,()->waiting.get(3,TimeUnit.SECONDS));
            assertTrue(assertThrows(StorageProviderException.class,()->requests.request("login",()->"unexpected")).retryAfterSeconds()>590);
        }finally{release.countDown();executor.shutdownNow();}
    }

    @Test void idBreadcrumbsUseRealNamesWithoutExtraDirectoryRequests(){
        var calls=new AtomicInteger();var renamed=new java.util.concurrent.atomic.AtomicBoolean(false);
        var client=new Cloud115Client((method,uri,headers,body)->{
            calls.incrementAndGet();var query=java.util.Arrays.stream(uri.getQuery().split("&")).map(v->v.split("=",2)).collect(java.util.stream.Collectors.toMap(v->v[0],v->v[1]));
            String parent=query.get("cid");List<Map<String,Object>> rows=switch(parent){
                case "0"->List.of(Map.of("cid","111","pid","0","n",renamed.get()?"更新后的目录":"同名目录"),Map.of("cid","222","pid","0","n","同名目录"));
                case "111"->List.of(Map.of("cid","333","pid","111","n","临时文件"));
                default->List.of();
            };
            return Fake.reply(Map.of("state",true,"count",rows.size(),"offset",0,"path",List.of(Map.of("cid",parent)),"data",rows));
        });
        var adapter=new Cloud115Storage(new Cloud115Runtime(client,new AccountRequests(Clock.systemUTC(),Duration.ZERO)),(u,c,p,n,a)->{}).createAdapter(services());var node=node();
        assertTrue(adapter.listFiles(node,"/111/333").isEmpty());
        assertEquals(List.of(new StorageAdapter.DirectoryBreadcrumb("/111","同名目录"),new StorageAdapter.DirectoryBreadcrumb("/111/333","临时文件")),adapter.directoryBreadcrumbs(node,"/111/333"));
        assertEquals(3,calls.get());assertEquals("/222",adapter.directoryBreadcrumbs(node,"/222").get(0).path());assertEquals(3,calls.get());
        renamed.set(true);adapter.refreshDirectory(node,"/111/333");adapter.listFiles(node,"/111/333");assertEquals("更新后的目录",adapter.directoryBreadcrumbs(node,"/111/333").get(0).name());assertEquals(6,calls.get());
    }

    @Test void quotaIsAccountCachedMalformedResultsAreNotCachedAndRefreshInvalidatesIt(){
        var calls=new AtomicInteger();var bad=new java.util.concurrent.atomic.AtomicBoolean(true);
        Cloud115Client.Transport transport=(method,uri,headers,body)->{calls.incrementAndGet();return Fake.reply(Map.of("state",true,"data",Map.of("space_info",bad.get()?Map.of():Map.of("all_total",Map.of("size","1.0E3"),"all_use",Map.of("size",250),"all_remain",Map.of("size","750")))));};
        var runtime=new Cloud115Runtime(new Cloud115Client(transport),new AccountRequests(Clock.systemUTC(),Duration.ZERO));
        var adapter=new Cloud115Storage(runtime,(u,c,p,size,a)->{}).createAdapter(services());var node=node();
        assertEquals(INVALID_RESPONSE,assertThrows(StorageProviderException.class,()->adapter.getStorageMetrics(node)).code());bad.set(false);
        assertEquals(new StorageMetrics(1000,250,750),adapter.getStorageMetrics(node));assertEquals(2,calls.get());
        adapter.getStorageMetrics(node,"/selected");assertEquals(2,calls.get());adapter.refreshDirectory(node,"/");adapter.getStorageMetrics(node);assertEquals(3,calls.get());
    }

    // ===== FIX-01 复核六轮组2：受限整件下载（downloadExclusive，原子共享暂存额度＋一件一份＋取消/欠账）=====
    @Test void exclusiveDownloadLandsExactlyOneRegisteredStagingCopyWithoutCacheBase()throws Exception{
        // 反例契约：100 字节预算下 60 字节件不得因「缓存底本＋借出副本」两份重叠占 120——
        // 受限路径恰落一份登记暂存文件，不经文件缓存。
        var api=new Fake();var stagingCreated=new AtomicInteger();var downloads=new AtomicInteger();
        var adapter=new Cloud115Storage(runtime(api),(u,c,p,s,a)->{downloads.incrementAndGet();try{Files.write(p,TEXT);}catch(Exception e){throw new IllegalStateException();}}).createAdapter(services(stagingCreated,false));
        var node=node();var file=adapter.listFiles(node,"/").get(0);
        var staged=adapter.downloadExclusive(node,file,"book-input-fixture",bytes->bytes<=TEXT.length,null);
        assertArrayEquals(TEXT,Files.readAllBytes(staged));
        assertEquals(1,stagingCreated.get(),"恰一份登记暂存副本（无缓存底本，峰值=文件本身）");
        assertEquals(1,downloads.get());
        assertEquals(1,api.links);
    }

    @Test void exclusiveDownloadRefusesOverBudgetBeforeAnyWriteOrTicketRequest()throws Exception{
        // 反例契约：权威大小（get_info）无法取得共享额度即在取票与建暂存之前拒绝——
        // 零写盘、零下载网络请求、零暂存文件。
        var api=new Fake();var stagingCreated=new AtomicInteger();
        var adapter=new Cloud115Storage(runtime(api),(u,c,p,s,a)->{throw new AssertionError("共享额度预留失败后仍发生了下载写盘");}).createAdapter(services(stagingCreated,false));
        var node=node();var file=adapter.listFiles(node,"/").get(0);
        var refused=assertThrows(StorageProviderException.class,()->adapter.downloadExclusive(node,file,"book-input-fixture",bytes->bytes<=TEXT.length-1,null));
        assertEquals(FILE_TOO_LARGE,refused.code());
        assertTrue(refused.getMessage().contains("未写入任何副本"),"安全提示不得泄露远端载荷："+refused.getMessage());
        assertEquals(0,stagingCreated.get());
        assertEquals(0,api.links,"共享额度预留先于取票：零下载网络请求");
    }

    @Test void exclusiveDownloadFailureCleansPartiallyWrittenStagingAndRethrowsOriginal()throws Exception{
        // 反例契约：部分写入后传输失败——已建暂存必须清理干净（无欠账），
        // 原始失败原样上抛（不得吞成未知错误）。
        var api=new Fake();var stagingCreated=new AtomicInteger();
        var adapter=new Cloud115Storage(runtime(api),(u,c,p,s,a)->{try{Files.write(p,Arrays.copyOf(TEXT,3));}catch(Exception e){throw new IllegalStateException();}throw new StorageProviderException(UNAVAILABLE,"远端传输中断");}).createAdapter(services(stagingCreated,false));
        var node=node();var file=adapter.listFiles(node,"/").get(0);
        var failed=assertThrows(StorageProviderException.class,()->adapter.downloadExclusive(node,file,"book-input-fixture",bytes->bytes<=TEXT.length,null));
        assertEquals(UNAVAILABLE,failed.code());
        assertEquals(1,stagingCreated.get());
        try(var remaining=Files.list(root)){assertEquals(0,remaining.filter(path->path.getFileName().toString().startsWith("stage-")).count(),"部分写入的暂存副本已清理干净");}
    }

    @Test void exclusiveDownloadFailureWithIncompleteCleanupReportsStagingDebtInsteadOfSilentLeak()throws Exception{
        // 反例契约：清理未完全成功——欠账路径经 cleanupDebtSink 交回宿主登记，
        // 磁盘上的登记路径保留（清理重试可回收），原始失败仍然上抛。
        var api=new Fake();var stagingCreated=new AtomicInteger();
        var adapter=new Cloud115Storage(runtime(api),(u,c,p,s,a)->{try{Files.write(p,TEXT);}catch(Exception e){throw new IllegalStateException();}throw new StorageProviderException(UNAVAILABLE,"远端传输中断");}).createAdapter(services(stagingCreated,true));
        var node=node();var file=adapter.listFiles(node,"/").get(0);
        var debt=new ArrayList<Path>();
        var failed=assertThrows(StorageProviderException.class,()->adapter.downloadExclusive(node,file,"book-input-fixture",bytes->bytes<=TEXT.length,debt::add));
        assertEquals(UNAVAILABLE,failed.code());
        assertEquals(1,debt.size(),"清理未完全成功：欠账路径恰上报一次");
        assertTrue(Files.exists(debt.get(0)),"登记路径保留在临时区，清理重试可回收");
    }

    @Test void exclusiveDownloadAtomicSharedQuotaRefusesSecondWhenFirstHoldsBudgetAndAllowsParallelWithinLimit()throws Exception{
        // 原反例（115 侧）：共享预算 50（TEXT=34B），A 持有 34B，B 大小未知/扫描偏小、实际 34B——
        // 写入前原子预留共享额度拒绝 B（零取票、零建暂存、峰值保持 34B）；
        // 预算放宽到 80B 时，A(34B) 与 B(34B) 真正并行下载（门闩同步重叠），合计 68B ≤ 80B；
        // 另覆盖部分写入后取消：清理部分副本且原样上抛取消异常。
        var api=new Fake();
        var stagingCreated=new AtomicInteger();
        var adapter=new Cloud115Storage(runtime(api),(u,c,p,s,a)->{
            try{Files.write(p,TEXT);}catch(Exception e){throw new IllegalStateException(e);}
        }).createAdapter(services(stagingCreated,false));
        var node=node();
        var listed=adapter.listFiles(node,"/");
        var fileA=listed.get(0);
        var fileBUnknown=VfsFile.builder().storageNodeId(node.getId()).providerType("CLOUD115")
                .remotePath(listed.get(1).getRemotePath()).fileName(listed.get(1).getFileName()).build();
        var sharedRemaining=new java.util.concurrent.atomic.AtomicLong(50);
        java.util.function.LongPredicate atomicReserve=bytes->{
            while(true){
                long rem=sharedRemaining.get();
                if(bytes>rem)return false;
                if(sharedRemaining.compareAndSet(rem,rem-bytes))return true;
            }
        };
        var stagedA=adapter.downloadExclusive(node,fileA,"t-a",atomicReserve,null);
        assertEquals(TEXT.length,Files.size(stagedA));
        assertEquals(50-TEXT.length,sharedRemaining.get());
        int linksBeforeB=api.links;
        var refused=assertThrows(StorageProviderException.class,
                ()->adapter.downloadExclusive(node,fileBUnknown,"t-b",atomicReserve,null));
        assertEquals(FILE_TOO_LARGE,refused.code());
        assertEquals(1,stagingCreated.get(),"B 必须零写盘拒绝，实测仅 A 一份（峰值 34B ≤ 50B）");
        assertEquals(linksBeforeB,api.links,"B 拒绝在取票之前");

        // 两件并行且合计不超限（预算 80B，34B+34B=68B ≤ 80B）。
        var bothInFlight=new CountDownLatch(2);
        var parallelApi=new Fake();
        var parallelCreated=new AtomicInteger();
        var parallelAdapter=new Cloud115Storage(runtime(parallelApi),(u,c,p,s,a)->{
            bothInFlight.countDown();
            try{
                if(!bothInFlight.await(10,TimeUnit.SECONDS))throw new AssertionError("115 两件未并行");
                Files.write(p,TEXT);
            }catch(Exception e){throw new IllegalStateException(e);}
        }).createAdapter(services(parallelCreated,false));
        var parallelRemaining=new java.util.concurrent.atomic.AtomicLong(80);
        java.util.function.LongPredicate parallelReserve=bytes->{
            while(true){
                long rem=parallelRemaining.get();
                if(bytes>rem)return false;
                if(parallelRemaining.compareAndSet(rem,rem-bytes))return true;
            }
        };
        var pool=Executors.newFixedThreadPool(2);
        try{
            var f1=pool.submit(()->parallelAdapter.downloadExclusive(node,fileA,"p-1",parallelReserve,null));
            var f2=pool.submit(()->parallelAdapter.downloadExclusive(node,fileBUnknown,"p-2",parallelReserve,null));
            assertEquals(TEXT.length,Files.size(f1.get(10,TimeUnit.SECONDS)));
            assertEquals(TEXT.length,Files.size(f2.get(10,TimeUnit.SECONDS)));
            assertEquals(0,bothInFlight.getCount(),"两件 115 必须真正并行下载");
            assertEquals(2,parallelCreated.get(),"一件一份，合计两份");
            assertEquals(80-2L*TEXT.length,parallelRemaining.get());
        }finally{pool.shutdownNow();}

        // 部分写入后取消：清理部分副本且原样上抛取消异常。
        var partialAdapter=new Cloud115Storage(runtime(api),new Cloud115Download.Downloader(){
            @Override public void download(java.net.URI uri,String cookie,Path target,long expected,String accessCookie){throw new AssertionError();}
            @Override public void download(java.net.URI uri,String cookie,Path target,long expected,String accessCookie,Runnable cancellation){
                try{Files.write(target,Arrays.copyOf(TEXT,10));}catch(Exception e){throw new IllegalStateException(e);}
                cancellation.run();
            }
        }).createAdapter(services(stagingCreated,false));
        var cancelDebt=new ArrayList<Path>();
        assertThrows(CancellationException.class,()->partialAdapter.downloadExclusive(
                node,fileA,"t-cancel",bytes->true,cancelDebt::add,
                ()->{throw new CancellationException("115 部分写入取消");}));
        assertTrue(cancelDebt.isEmpty());
        try(var remaining=Files.list(root)){
            assertEquals(3,remaining.filter(path->path.getFileName().toString().startsWith("stage-")).count(),
                    "仅剩 stagedA 与并行两件（取消的部分写入已清）");
        }
    }

}
