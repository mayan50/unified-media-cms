package com.unifiedmedia.cms.plugins.quark;

import com.fasterxml.jackson.databind.*;
import com.unifiedmedia.cms.pipeline.core.*;
import com.unifiedmedia.cms.pipeline.spi.*;
import com.unifiedmedia.cms.storage.spi.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;
import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.time.*;
import java.util.*;
import java.util.concurrent.atomic.AtomicInteger;
import static com.unifiedmedia.cms.storage.spi.StorageProviderException.Code.*;
import static org.junit.jupiter.api.Assertions.*;

class QuarkStorageTest {
    @TempDir Path root;
    static StorageConnection node(String account) {return new StorageConnection(){
        public UUID getId(){return UUID.nameUUIDFromBytes(account.getBytes(StandardCharsets.UTF_8));}public String getName(){return "夸克测试";}public String getProviderType(){return "QUARK";}public Boolean getIsReadonly(){return false;}public Boolean getIsMaintaining(){return false;}public String getConnectionConfig(){return "test";}
        public Map<String,Object> getConfig(){return Map.of("accountId",account,"cookie",Map.of("$secretRef","managed:test"));}
    };}
    final class Fixture implements FileContentCache,TemporaryFileService {
        String cookie="__pus=test-session";int loads,renewals;boolean acceptRenewal=true;
        final Map<String,Path> cached=new HashMap<>();
        public boolean isEnabled(){return true;}
        public Path acquire(ContentIdentity identity,ContentLoader loader){if(cached.containsKey(identity.opaqueKey()))return cached.get(identity.opaqueKey());try{var path=Files.createTempFile(root,"quark-",".tmp");loader.writeTo(path);cached.put(identity.opaqueKey(),path);loads++;return path;}catch(StorageProviderException known){throw known;}catch(Exception failure){throw new IllegalStateException(failure);}}
        public Path createWorkspaceFile(UUID id,String name){return createStagingFile();}
        public Path createStagingFile(){try{return Files.createTempFile(root,"staging-",".tmp");}catch(IOException failure){throw new IllegalStateException(failure);}}
        public CleanupResult releaseFile(Path path){return new CleanupResult(0,0,1);}public CleanupResult releaseWorkspace(UUID id){return new CleanupResult(0,0,0);}
        StoragePluginServices services(){return new StoragePluginServices(value->Optional.of(new PipelineResolvedSecret(){boolean closed;public byte[] copyBytes(){return cookie.getBytes(StandardCharsets.UTF_8);}public boolean isClosed(){return closed;}public void close(){closed=true;}}),this,this,(n,f,b,a)->{renewals++;if(acceptRenewal)cookie=new String(a);return acceptRenewal;});}
    }
    record Remote(String id,String parent,String name,boolean directory,byte[] bytes,long modified){}
    static final class RemoteApi implements QuarkClient.Transport {
        final Map<String,Remote> files=new LinkedHashMap<>();final Map<String,Integer> calls=new HashMap<>();
        String account="42",renew="",failure="",uploadName,uploadParent,uploadFid;boolean multipart,brokenHash,omitHashes,renameOnCollision,refusePlacement,losePlacementReply,hideCreatedDirectories;int writes,downloads;long seq=10;
        final ByteArrayOutputStream upload=new ByteArrayOutputStream();String uploadSha,uploadMd5;
        Remote put(String parent,String name,String content){var row=new Remote("id"+(++seq),parent,name,false,content.getBytes(StandardCharsets.UTF_8),100);files.put(row.id(),row);return row;}
        Remote dir(String parent,String name){var row=new Remote("dir"+(++seq),parent,name,true,new byte[0],100);files.put(row.id(),row);return row;}
        Map<String,Object> row(Remote r){var row=new LinkedHashMap<String,Object>(Map.of("fid",r.id(),"pdir_fid",r.parent(),"file_name",r.name(),"file",!r.directory(),"size",r.bytes().length,"updated_at",r.modified(),"sha1",QuarkClient.hash(r.bytes(),"SHA-1"),"md5",QuarkClient.hash(r.bytes(),"MD5")));if(omitHashes){row.remove("sha1");row.remove("md5");}return row;}
        public QuarkClient.Reply send(String method,URI uri,Map<String,String> headers,byte[] bytes) {
            String path=uri.getPath();calls.merge(path,1,Integer::sum);
            try {
                JsonNode body=bytes==null?QuarkClient.JSON.createObjectNode():path.contains("/1/clouddrive/")?QuarkClient.JSON.readTree(bytes):QuarkClient.JSON.createObjectNode();
                var q=new HashMap<String,String>();if(uri.getRawQuery()!=null)for(String p:uri.getRawQuery().split("&")){String[] pair=p.split("=",2);q.put(URLDecoder.decode(pair[0],StandardCharsets.UTF_8),pair.length==2?URLDecoder.decode(pair[1],StandardCharsets.UTF_8):"");}
                Map<String,Object> result=new LinkedHashMap<>(Map.of("status",200,"code",0,"data",Map.of()));
                if(uri.getHost().endsWith(".aliyuncs.com")||uri.getHost().endsWith(".pds.quark.cn")) {
                    assertFalse(headers.containsKey("Cookie"));assertTrue(headers.containsKey("Authorization"));
                    if(method.equals("PUT"))upload.writeBytes(bytes);
                    return new QuarkClient.Reply(200,Map.of("ETag",List.of("\""+"a".repeat(32)+"\"")),new byte[0]);
                }
                assertTrue(uri.getHost().endsWith("quark.cn"));
                if(path.equals(failure))throw new StorageProviderException(UNAVAILABLE);
                if(path.equals("/account/info")){assertEquals("pc",q.get("fr"));assertEquals("pc",q.get("platform"));result.clear();result.putAll(Map.of("success",true,"code","OK","data",Map.of("uid",account)));}
                else if(path.endsWith("/file/sort")) {
                    var rows=files.values().stream().filter(f->f.parent().equals(q.get("pdir_fid"))&&(!hideCreatedDirectories||!f.directory())).toList();int page=Integer.parseInt(q.get("_page")),size=Integer.parseInt(q.get("_size")),from=(page-1)*size;
                    result.put("data",Map.of("list",rows.subList(Math.min(from,rows.size()),Math.min(from+size,rows.size())).stream().map(this::row).toList()));result.put("metadata",Map.of("_total",rows.size()));
                }else if(path.endsWith("/file/info")) {
                    var value=files.get(q.get("fid"));
                    if(value==null)return new QuarkClient.Reply(404,Map.of(),new byte[0]);else result.put("data",row(value));
                }else if(path.endsWith("/member"))result.put("data",Map.of("total_capacity",1000,"use_capacity",300));
                else if(path.endsWith("/file/download")){downloads++;result.put("data",List.of(Map.of("fid",body.path("fids").get(0).asText(),"download_url","https://dl.quark.cn/"+body.path("fids").get(0).asText())));}
                else if(path.endsWith("/file/rename")){writes++;String id=body.path("fid").asText();var old=files.get(id);String target=body.path("file_name").asText();if(renameOnCollision&&files.values().stream().anyMatch(f->!f.id().equals(id)&&f.parent().equals(old.parent())&&f.name().equals(target)))throw new StorageProviderException(CONFLICT);if(refusePlacement&&id.equals(uploadFid)&&target.equals("作品.txt"))throw new StorageProviderException(UNAVAILABLE);files.put(id,new Remote(id,old.parent(),target,old.directory(),old.bytes(),old.modified()+1));if(losePlacementReply&&id.equals(uploadFid)&&target.equals("作品.txt"))throw new StorageProviderException(UNAVAILABLE);}
                else if(path.endsWith("/file/delete")){writes++;files.remove(body.path("filelist").get(0).asText());}
                else if(path.endsWith("/file/upload/pre")) {
                    writes++;uploadName=body.path("file_name").asText();if(renameOnCollision&&files.values().stream().anyMatch(f->f.name().equals(uploadName)))uploadName+=" (1)";uploadFid="id"+(++seq);uploadParent=body.path("pdir_fid").asText();upload.reset();
                    assertFalse(body.path("same_path_reuse").asBoolean());result.put("data",Map.of("fid",uploadFid,"task_id","upload-task","bucket","testbucket","obj_key","test-object","upload_id","upload-id","upload_url","http://pds.quark.cn","auth_info","scoped","callback",Map.of("callbackUrl","https://drive.quark.cn/callback")));result.put("metadata",Map.of("part_size",4));
                }else if(path.endsWith("/file/update/hash")) {
                    uploadSha=body.path("sha1").asText();uploadMd5=body.path("md5").asText();result.put("data",Map.of("finish",!multipart));
                    if(!multipart){var row=new Remote(uploadFid,uploadParent,uploadName,false,"新内容".getBytes(StandardCharsets.UTF_8),100);files.put(row.id(),row);if(brokenHash)files.put(row.id(),new Remote(row.id(),row.parent(),row.name(),false,"假内容".getBytes(StandardCharsets.UTF_8),100));}
                }else if(path.endsWith("/file/upload/auth")){String meta=body.path("auth_meta").asText();if(meta.startsWith("PUT"))assertTrue(meta.startsWith("PUT\n\napplication/octet-stream\n"));assertTrue(meta.split("\n")[3].matches("[A-Z][a-z]{2}, [0-9]{2} [A-Z][a-z]{2} [0-9]{4} [0-9]{2}:[0-9]{2}:[0-9]{2} GMT"),"Upload signature must use a two-digit HTTP date");result.put("data",Map.of("auth_key","temporary-scoped-authorization"));}
                else if(path.endsWith("/file/upload/finish")) {var row=new Remote(uploadFid,uploadParent,uploadName,false,upload.toByteArray(),100);files.put(row.id(),row);}
                else if(path.endsWith("/file")){writes++;var created=dir(body.path("pdir_fid").asText(),body.path("file_name").asText());result.put("data",Map.of("finish",true,"fid",created.id()));}
                Map<String,List<String>> responseHeaders=renew.isBlank()?Map.of():Map.of("Set-Cookie",List.of("__puus="+renew+"; Domain=.quark.cn; Path=/; Secure"));
                return new QuarkClient.Reply(200,responseHeaders,QuarkClient.JSON.writeValueAsBytes(result));
            }catch(IOException invalid){throw new AssertionError(invalid);}
        }
    }
    StorageAdapter adapter(RemoteApi api,Fixture fixture){return new QuarkStorage(new QuarkRuntime(new QuarkClient(api),Duration.ZERO),(uri,cookie,target,size)->{assertEquals("dl.quark.cn",uri.getHost());try{var match=api.files.get(uri.getPath().substring(1));assertEquals(size,match.bytes().length);Files.write(target,match.bytes());}catch(IOException failure){throw new IllegalStateException(failure);}}).createAdapter(fixture.services());}

    @Test void completePaginationAndNamesStaySeparateFromIds(){var api=new RemoteApi();for(int i=0;i<1001;i++)api.put("0","小说"+i+".txt","正文");var f=new Fixture();var adapter=adapter(api,f);var rows=adapter.listFiles(node("42"),"/");assertEquals(1001,rows.size());assertEquals(2,api.calls.get("/1/clouddrive/file/sort"));assertTrue(rows.stream().allMatch(r->r.getFormat()==MediaFormat.TXT&&r.getRemotePath().startsWith("/id")));adapter.listFiles(node("42"),"/");assertEquals(2,api.calls.get("/1/clouddrive/file/sort"));}
    @Test void opaqueFileDownloadDoesNotRescanThousandsOfSiblings()throws Exception{
        var api=new RemoteApi();for(int i=0;i<7662;i++)api.put("0","小说"+i+".txt","正文");
        String id="a".repeat(32);api.files.put(id,new Remote(id,"0","目标作品.txt",false,"目标正文".getBytes(StandardCharsets.UTF_8),100));
        var fixture=new Fixture();var adapter=adapter(api,fixture);var input=VfsFile.builder().remotePath("/"+id).build();
        assertEquals("目标正文",Files.readString(adapter.downloadToSandbox(node("42"),input,"large-parent")));
        adapter.downloadToSandbox(node("42"),input,"cached");
        assertFalse(api.calls.containsKey("/1/clouddrive/file/sort"));assertEquals(1,api.downloads);assertEquals(4,api.calls.get("/1/clouddrive/file/info"));
        api.files.put(id,new Remote(id,"other-parent","目标作品.txt",false,"目标正文".getBytes(StandardCharsets.UTF_8),100));
        assertThrows(StorageProviderException.class,()->adapter.downloadToSandbox(node("42"),input,"moved"));
        assertEquals(1,api.downloads);
    }
    @Test void breadcrumbsAndCanonicalNamesReuseDirectoryMetadata(){var api=new RemoteApi();var dir=api.dir("0","中文目录");var row=api.put(dir.id(),"作品.txt","正文");var adapter=adapter(api,new Fixture());assertEquals("/"+dir.id()+"/"+row.id(),adapter.canonicalPath(node("42"),"/中文目录/作品.txt"));assertEquals(List.of(new StorageAdapter.DirectoryBreadcrumb("/"+dir.id(),"中文目录")),adapter.directoryBreadcrumbs(node("42"),"/"+dir.id()));}
    @Test void explicitRefreshSeesExternalChanges(){var api=new RemoteApi();var adapter=adapter(api,new Fixture());assertTrue(adapter.listFiles(node("42"),"/").isEmpty());api.put("0","新增.txt","正文");assertTrue(adapter.listFiles(node("42"),"/").isEmpty());adapter.refreshDirectory(node("42"),"/");assertEquals(1,adapter.listFiles(node("42"),"/").size());}
    @Test void failedListingIsNotCachedAsEmpty(){var api=new RemoteApi();api.failure="/1/clouddrive/file/sort";var adapter=adapter(api,new Fixture());assertThrows(StorageProviderException.class,()->adapter.listFiles(node("42"),"/"));api.failure="";api.put("0","作品.txt","正文");assertEquals(1,adapter.listFiles(node("42"),"/").size());}
    @Test void anotherAccountCannotReadCachedData(){var api=new RemoteApi();var adapter=adapter(api,new Fixture());adapter.listFiles(node("42"),"/");assertEquals(AUTH_REQUIRED,assertThrows(StorageProviderException.class,()->adapter.listFiles(node("43"),"/")).code());}
    @Test void rotationUsesExistingCredentialPortAndPersistsNoPlainConfiguration(){var api=new RemoteApi();api.renew="renewed";var fixture=new Fixture();adapter(api,fixture).listFiles(node("42"),"/");assertEquals(1,fixture.renewals);assertTrue(fixture.cookie.contains("__puus=renewed"));assertTrue(node("42").getConfig().get("cookie") instanceof Map);}
    @Test void changedCredentialIsNotOverwrittenByRenewal(){var api=new RemoteApi();api.renew="renewed";var f=new Fixture();f.acceptRenewal=false;assertEquals(CONFLICT,assertThrows(StorageProviderException.class,()->adapter(api,f).listFiles(node("42"),"/")).code());assertEquals("__pus=test-session",f.cookie);}
    @Test void largeDirectoryUsesLargerPagesAndKeepsTheCompleteCachedListing() {
        var api = new RemoteApi();
        for (int i = 0; i < 2501; i++) api.put("0", "作品" + i + ".txt", "正文");
        var storage = adapter(api, new Fixture());
        assertEquals(2501, storage.listFiles(node("42"), "/").size());
        assertEquals(3, api.calls.get("/1/clouddrive/file/sort"));
        assertEquals(2501, storage.listFiles(node("42"), "/").size());
        assertEquals(3, api.calls.get("/1/clouddrive/file/sort"));
    }
    @Test void deletedOpaqueFileIsAbsentButTransportFailureIsNotAnEmptyResult() {
        var api = new RemoteApi();
        var storage = adapter(api, new Fixture());
        assertFalse(storage.exists(node("42"), "/" + "a".repeat(32)));
        assertEquals(1, api.calls.get("/1/clouddrive/file/info"));
        assertFalse(api.calls.containsKey("/1/clouddrive/file/sort"));
        api.failure = "/1/clouddrive/file/info";
        assertEquals(UNAVAILABLE, assertThrows(StorageProviderException.class,
                () -> storage.exists(node("42"), "/" + "b".repeat(32))).code());
    }
    @Test void capacityIsRealAndRefreshable(){var api=new RemoteApi();var adapter=adapter(api,new Fixture());assertEquals(new StorageMetrics(1000,300,700),adapter.getStorageMetrics(node("42")));adapter.getStorageMetrics(node("42"));assertEquals(1,api.calls.get("/1/clouddrive/member"));}
    @Test void downloadAndFileCacheArePermissionAndVersionChecked()throws Exception{var api=new RemoteApi();var row=api.put("0","作品.txt","正文");var fixture=new Fixture();var adapter=adapter(api,fixture);var input=adapter.listFiles(node("42"),"/").get(0);assertEquals("正文",Files.readString(adapter.downloadToSandbox(node("42"),input,"task")));adapter.downloadToSandbox(node("42"),input,"task");assertEquals(1,api.downloads);assertEquals(1,fixture.loads);api.files.remove(row.id());assertEquals(NOT_FOUND,assertThrows(StorageProviderException.class,()->adapter.downloadToSandbox(node("42"),input,"task")).code());}
    @Test void duplicateNamesCannotResolveArbitrarily(){var api=new RemoteApi();api.put("0","同名.txt","甲");api.put("0","同名.txt","乙");assertEquals(CONFLICT,assertThrows(StorageProviderException.class,()->adapter(api,new Fixture()).canonicalPath(node("42"),"/同名.txt")).code());}
    @Test void changedSourceAndRenameConflictNeverMutate(){var api=new RemoteApi();var row=api.put("0","原名.txt","正文");var adapter=adapter(api,new Fixture());String path="/"+row.id();var revision=adapter.sourceRevision(node("42"),path);api.put("0","冲突.txt","内容");assertEquals(CONFLICT,assertThrows(StorageProviderException.class,()->adapter.renameSourceAndGetPath(node("42"),path,"/冲突.txt",revision)).code());assertEquals(0,api.writes);api.files.put(row.id(),new Remote(row.id(),row.parent(),"外部改名.txt",false,row.bytes(),101));assertEquals(CONFLICT,assertThrows(StorageProviderException.class,()->adapter.deleteSource(node("42"),path,revision)).code());assertEquals(0,api.writes);}
    @Test void renameKeepsIdAndDeleteMovesOnlyRequestedFile(){var api=new RemoteApi();var row=api.put("0","原名.txt","正文");var other=api.put("0","无关.txt","其他");var adapter=adapter(api,new Fixture());String path="/"+row.id();assertEquals(path,adapter.renameSourceAndGetPath(node("42"),path,"/新名.txt",adapter.sourceRevision(node("42"),path)));assertEquals("新名.txt",adapter.listFiles(node("42"),path).get(0).getFileName());adapter.deleteSource(node("42"),path,adapter.sourceRevision(node("42"),path));assertFalse(api.files.containsKey(row.id()));assertTrue(api.files.containsKey(other.id()));}
    @Test void hashPublicationChecksNewObjectBeforeReplacingOld()throws Exception{var api=new RemoteApi();var old=api.put("0","作品.txt","旧内容");var adapter=adapter(api,new Fixture());var input=Files.writeString(root.resolve("new.txt"),"新内容");String result=adapter.publishFromSandbox(node("42"),input,"/"+old.id());assertNotEquals("/"+old.id(),result);assertFalse(api.files.containsKey(old.id()));assertEquals("作品.txt",adapter.listFiles(node("42"),result).get(0).getFileName());int writes=api.writes;assertEquals(result,adapter.publishFromSandbox(node("42"),input,result));assertEquals(writes,api.writes);}
    @Test void mismatchedUploadNeverDeletesOriginal()throws Exception{var api=new RemoteApi();var old=api.put("0","作品.txt","旧内容");api.brokenHash=true;var adapter=adapter(api,new Fixture());var input=Files.writeString(root.resolve("new.txt"),"新内容");assertEquals(CONFLICT,assertThrows(StorageProviderException.class,()->adapter.publishFromSandbox(node("42"),input,"/"+old.id())).code());assertTrue(api.files.containsKey(old.id()));}
    @Test void multipartUploadStreamsAllPartsWithoutAccountCookieAndCreatesParents()throws Exception{var api=new RemoteApi();api.multipart=true;var adapter=adapter(api,new Fixture());Path input=Files.writeString(root.resolve("new.txt"),"分片测试内容");String path=adapter.publishFromSandbox(node("42"),input,"/新目录/作品.txt");var object=api.files.get(path.substring(path.lastIndexOf('/')+1));assertArrayEquals(Files.readAllBytes(input),object.bytes());assertEquals("作品.txt",object.name());assertEquals(6,api.calls.entrySet().stream().filter(e->e.getKey().equals("/test-object")).mapToInt(Map.Entry::getValue).sum());}
    @Test void hostileDownloadUrlsAndCookieInjectionAreRejected(){for(String url:List.of("https://quark.cn.evil.test/a","http://dl.quark.cn/a","https://user:pass@dl.quark.cn/a","https://dl.quark.cn:8080/a","https://127.0.0.1/a"))assertThrows(StorageProviderException.class,()->QuarkClient.downloadUri(url));assertThrows(StorageProviderException.class,()->QuarkClient.cookie("__pus=a\r\nX-Evil: x".toCharArray()));}
    @Test void transientReadMayRetryOnceButWritesAndAuthenticationNeverReplay() {
        for (String method : List.of("GET", "POST")) {
            var count = new AtomicInteger();
            var client = new QuarkClient((verb, url, headers, body) -> {
                if (count.incrementAndGet() == 1) throw new StorageProviderException(UNAVAILABLE);
                return new QuarkClient.Reply(200, Map.of(), "{\"status\":200,\"code\":0,\"data\":{}}".getBytes(StandardCharsets.UTF_8));
            });
            var session = new QuarkRuntime(client, Duration.ZERO).loginSession("__pus=test");
            if (method.equals("GET")) { session.api("/file/sort", method, Map.of(), null); assertEquals(2, count.get()); }
            else { assertThrows(StorageProviderException.class, () -> session.api("/file/rename", method, Map.of(), Map.of())); assertEquals(1, count.get()); }
        }
        var count = new AtomicInteger();
        var session = new QuarkRuntime(new QuarkClient((method, url, headers, body) -> {
            count.incrementAndGet(); return new QuarkClient.Reply(401, Map.of(), new byte[0]);
        }), Duration.ZERO).loginSession("__pus=test");
        assertEquals(AUTH_REQUIRED, assertThrows(StorageProviderException.class, () -> session.api("/file/sort", "GET", Map.of(), null)).code());
        assertEquals(1, count.get());
    }
    @Test void rateLimitsHaveNoAutomaticWriteReplay(){var count=new AtomicInteger();var client=new QuarkClient((method,url,headers,body)->{count.incrementAndGet();return new QuarkClient.Reply(429,Map.of("Retry-After",List.of("120")),new byte[0]);});var session=new QuarkRuntime(client,Duration.ZERO).loginSession("__pus=test");assertEquals(RATE_LIMITED,assertThrows(StorageProviderException.class,()->session.api("/file/rename","POST",Map.of(),Map.of())).code());assertThrows(StorageProviderException.class,()->session.api("/file/rename","POST",Map.of(),Map.of()));assertEquals(1,count.get());}
    @Test void qrLoginIsLocalImageAndReturnsOnlyPublicSnapshot(){var client=new QuarkClient((method,url,headers,body)->{String path=url.getPath();Object response=path.endsWith("getTokenForQrcodeLogin")?Map.of("status",2000000,"data",Map.of("members",Map.of("token","qr-test-token"))):Map.of("status",50004001);try{return new QuarkClient.Reply(200,Map.of(),QuarkClient.JSON.writeValueAsBytes(response));}catch(IOException invalid){throw new AssertionError(invalid);}});try(var login=new QuarkLogin(new QuarkRuntime(client,Duration.ZERO),"qr",new char[0])){assertEquals((byte)137,login.qrImage()[0]);assertEquals(StorageLoginFlow.State.WAITING,login.poll().state());assertThrows(StorageProviderException.class,login::credentials);}}
    @Test void cookieLoginVerifiesAccountAndConsumesDriveSession(){var api=new RemoteApi();api.renew="fresh";try(var login=new QuarkLogin(new QuarkRuntime(new QuarkClient(api),Duration.ZERO),"cookie","__pus=test".toCharArray());var credentials=login.credentials()){assertEquals("42",credentials.ordinary().get("accountId"));assertTrue(new String(credentials.sensitive().get("cookie")).contains("__puus=fresh"));assertEquals(StorageLoginFlow.State.AUTHORIZED,login.poll().state());}}
    @Test void scannedTicketUsesPassportResponseAndKeepsDriveCookie() {
        var calls=new ArrayList<String>();
        var client=new QuarkClient((method,url,headers,body)->{
            String path=url.getPath();calls.add(path);Object response;Map<String,List<String>> cookies=Map.of();
            if(path.endsWith("getTokenForQrcodeLogin"))response=Map.of("status",2000000,"data",Map.of("members",Map.of("token","qr-test-token")));
            else if(path.endsWith("getServiceTicketByQrcodeToken"))response=Map.of("status",2000000,"data",Map.of("members",Map.of("service_ticket","test-ticket")));
            else if(path.equals("/account/info")) {
                assertTrue(url.getRawQuery().contains("st=test-ticket"));assertTrue(url.getRawQuery().contains("platform=pc"));
                response=Map.of("success",true,"code","OK","data",Map.of("nickname","测试账号","avatarUri","https://example.test/avatar","mobilekps","opaque-profile","config",Map.of()));cookies=Map.of("Set-Cookie",List.of("__pus=passport; Domain=.quark.cn; Path=/; Secure","__uid=42; Domain=.quark.cn; Path=/; Secure"));
            } else {
                assertEquals("/1/clouddrive/config",path);assertTrue(headers.get("Cookie").contains("__pus=passport"));
                response=Map.of("status",200,"code",0,"data",Map.of());cookies=Map.of("Set-Cookie",List.of("__puus=drive; Domain=.quark.cn; Path=/; Secure"));
            }
            try{return new QuarkClient.Reply(200,cookies,QuarkClient.JSON.writeValueAsBytes(response));}catch(IOException invalid){throw new AssertionError(invalid);}
        });
        try(var login=new QuarkLogin(new QuarkRuntime(client,Duration.ZERO),"qr",new char[0])) {
            assertEquals(StorageLoginFlow.State.AUTHORIZED,login.poll().state());
            try(var credentials=login.credentials()){assertEquals("42",credentials.ordinary().get("accountId"));assertTrue(new String(credentials.sensitive().get("cookie")).contains("__puus=drive"));}
            assertEquals(1,Collections.frequency(calls,"/account/info"));
        }
    }
    @Test void passportSuccessWithoutIdentityIsNotAnAuthorizedAccount() {
        for(var data:List.of(Map.of("success",true,"code","OK","data",Map.of()),Map.of("success",false,"code","INVALID_SESSION","data",Map.of("uid","42")))) {
            var client=new QuarkClient((method,url,headers,body)->{try{return new QuarkClient.Reply(200,Map.of(),QuarkClient.JSON.writeValueAsBytes(data));}catch(IOException invalid){throw new AssertionError(invalid);}});
            assertEquals(AUTH_REQUIRED,assertThrows(StorageProviderException.class,()->new QuarkLogin(new QuarkRuntime(client,Duration.ZERO),"cookie","__pus=test; __uid=42".toCharArray())).code());
        }
    }

    @Test void uploadReadbackIsReusedByTheNextDownload()throws Exception {
        var api=new RemoteApi();api.multipart=true;api.omitHashes=true;
        var fixture=new Fixture();var storage=adapter(api,fixture);
        Path input=Files.writeString(root.resolve("cache.txt"),"上传校验通过的正文可复用");
        String path=storage.publishFromSandbox(node("42"),input,"/作品.txt");
        assertEquals(1,api.downloads);
        Path downloaded=storage.downloadToSandbox(node("42"),VfsFile.builder().remotePath(path).build(),"next-read");
        assertArrayEquals(Files.readAllBytes(input),Files.readAllBytes(downloaded));
        assertEquals(1,api.downloads,"The verified upload readback must not be downloaded again");
    }

    @Test void createdDirectoryReceiptWorksBeforeTheParentListingCatchesUp()throws Exception {
        var api=new RemoteApi();api.multipart=true;api.hideCreatedDirectories=true;
        var storage=adapter(api,new Fixture());Path input=Files.writeString(root.resolve("receipt.txt"),"目录创建回执确认");
        String path=storage.publishFromSandbox(node("42"),input,"/新目录/作品.txt");
        var uploaded=api.files.get(path.substring(path.lastIndexOf('/')+1));
        assertArrayEquals(Files.readAllBytes(input),uploaded.bytes());
        assertEquals("新目录",api.files.get(uploaded.parent()).name());
        assertEquals(1,api.calls.get("/1/clouddrive/file"));
    }

    @Test void uploadHttpDateIsStableForSingleDigitDaysAndOtherLocales() {
        assertEquals("Sun, 01 Nov 2026 14:09:02 GMT",QuarkUpload.HTTP_DATE.format(Instant.parse("2026-11-01T14:09:02Z")));
        assertEquals("Fri, 09 Jan 2026 00:00:00 GMT",QuarkUpload.HTTP_DATE.format(Instant.parse("2026-01-09T00:00:00Z")));
        assertEquals("Sat, 31 Oct 2026 00:00:00 GMT",QuarkUpload.HTTP_DATE.format(Instant.parse("2026-10-31T00:00:00Z")));
    }

    @Test void downloadUsesDesktopIdentityWithoutChangingOtherRequests() {
        var calls=new ArrayList<String>();
        var client=new QuarkClient((method,url,headers,body)->{
            boolean desktop=headers.get("User-Agent").contains("quark-cloud-drive/");
            calls.add(url.getPath()+":"+desktop);
            assertEquals("__pus=test-session",headers.get("Cookie"));
            if(url.getPath().endsWith("/file/download")) {
                assertEquals("POST",method);
                assertTrue(new String(body,StandardCharsets.UTF_8).contains("existing-file"));
                if(!desktop)return new QuarkClient.Reply(400,Map.of(),"{\"status\":400,\"code\":23018}".getBytes(StandardCharsets.UTF_8));
            } else assertFalse(desktop);
            return new QuarkClient.Reply(200,Map.of(),"{\"status\":200,\"code\":0}".getBytes(StandardCharsets.UTF_8));
        });
        client.request(QuarkClient.API+"/file/info","GET",Map.of("fid","existing-file"),null,"__pus=test-session");
        client.request(QuarkClient.API+"/file/download","POST",Map.of(),Map.of("fids",List.of("existing-file")),"__pus=test-session");
        assertEquals(List.of("/1/clouddrive/file/info:false","/1/clouddrive/file/download:true"),calls);
    }

    @Test void webDownloadSizeLimitIsNotReportedAsTemporaryTransportFailure() {
        var limited=new QuarkClient.Reply(400,Map.of(),"{\"status\":400,\"code\":23018,\"message\":\"vendor-private-diagnostic\"}".getBytes(StandardCharsets.UTF_8));
        var failure=assertThrows(StorageProviderException.class,()->QuarkClient.checked(limited));
        assertEquals(FILE_TOO_LARGE,failure.code());
        assertFalse(failure.getMessage().contains("vendor-private-diagnostic"));
        var unrelated=new QuarkClient.Reply(400,Map.of(),"{\"status\":400,\"code\":123}".getBytes(StandardCharsets.UTF_8));
        assertEquals(UNAVAILABLE,assertThrows(StorageProviderException.class,()->QuarkClient.checked(unrelated)).code());
        assertEquals(UNAVAILABLE,assertThrows(StorageProviderException.class,()->QuarkClient.checked(new QuarkClient.Reply(400,Map.of(),new byte[0]))).code());
    }

    @Test void profileRequiresAccountCookieAndStillProtectsAccountBinding() {
        var client=new QuarkClient((method,url,headers,body)->{
            Object response=url.getPath().equals("/account/info")?Map.of("success",true,"code","OK","data",Map.of("nickname","测试账号","mobilekps","opaque-profile")):Map.of("status",200,"code",0,"data",Map.of());
            try{return new QuarkClient.Reply(200,Map.of(),QuarkClient.JSON.writeValueAsBytes(response));}catch(IOException invalid){throw new AssertionError(invalid);}
        });
        var runtime=new QuarkRuntime(client,Duration.ZERO);
        assertEquals(AUTH_REQUIRED,assertThrows(StorageProviderException.class,()->new QuarkLogin(runtime,"cookie","__pus=test".toCharArray())).code());
        try(var login=new QuarkLogin(runtime,"cookie","__pus=test; __uid=42".toCharArray());var credentials=login.credentials()){assertEquals("42",credentials.ordinary().get("accountId"));}
        var f=new Fixture();f.cookie="__pus=test; __uid=99";
        assertEquals(AUTH_REQUIRED,assertThrows(StorageProviderException.class,()->runtime.session(node("42"),f.services(),session->session.verifyAccount())).code());
    }

    @Test void rotatingVerifiedCookieKeepsDirectoryCacheAndRootIsNotRepeated() {
        var api=new RemoteApi();api.put("0","测试.txt","正文");var counter=new AtomicInteger();
        var client=new QuarkClient((method,url,headers,body)->{api.renew="rotated-"+counter.incrementAndGet();return api.send(method,url,headers,body);});
        var fixture=new Fixture();var adapter=new QuarkStorage(new QuarkRuntime(client,Duration.ZERO),(uri,cookie,target,size)->{throw new AssertionError("Unexpected download");}).createAdapter(fixture.services());
        adapter.listFiles(node("42"),"/");
        for(int i=0;i<3;i++){assertEquals(1,adapter.listFiles(node("42"),"/").size());assertTrue(adapter.directoryBreadcrumbs(node("42"),"/").isEmpty());}
        assertEquals(1,api.calls.get("/account/info"));assertEquals(1,api.calls.get("/1/clouddrive/file/sort"));assertEquals(1,fixture.renewals);
        adapter.refreshDirectory(node("42"),"/");adapter.listFiles(node("42"),"/");assertEquals(2,api.calls.get("/1/clouddrive/file/sort"));
    }

    @Test void genericDirectoryDeletionUsesRecycleAndNeverDeletesRoot() {
        var api=new RemoteApi();var dir=api.dir("0","测试目录");var other=api.dir("0","保留目录");var adapter=adapter(api,new Fixture());
        assertThrows(StorageProviderException.class,()->adapter.delete(node("42"),"/"));assertEquals(0,api.writes);
        adapter.delete(node("42"),"/"+dir.id());assertFalse(api.files.containsKey(dir.id()));assertTrue(api.files.containsKey(other.id()));
    }

    @Test void uploadWithoutRemoteHashesMustReadBackBeforeReplacing()throws Exception {
        var api=new RemoteApi();api.omitHashes=true;var old=api.put("0","作品.txt","旧内容");var adapter=adapter(api,new Fixture());var input=Files.writeString(root.resolve("new.txt"),"新内容");
        String uploaded=adapter.publishFromSandbox(node("42"),input,"/"+old.id());
        assertFalse(api.files.containsKey(old.id()));assertEquals(1,api.downloads);assertEquals("新内容",new String(api.files.get(uploaded.substring(1)).bytes(),StandardCharsets.UTF_8));
    }

    @Test void serverRenamedUploadIsIdentifiedByReceiptAndRenamedBeforeOldRemoval()throws Exception {
        var api=new RemoteApi();api.renameOnCollision=true;var old=api.put("0","作品.txt","旧内容");var adapter=adapter(api,new Fixture());var input=Files.writeString(root.resolve("new.txt"),"新内容");
        String uploaded=adapter.publishFromSandbox(node("42"),input,"/"+old.id());assertFalse(api.files.containsKey(old.id()));assertEquals("作品.txt",api.files.get(uploaded.substring(1)).name());
    }

    @Test void failedPlacementRestoresOldNameAndKeepsBothContents()throws Exception {
        var api=new RemoteApi();api.renameOnCollision=true;api.refusePlacement=true;var old=api.put("0","作品.txt","旧内容");var adapter=adapter(api,new Fixture());var input=Files.writeString(root.resolve("new.txt"),"新内容");
        assertEquals(UNAVAILABLE,assertThrows(StorageProviderException.class,()->adapter.publishFromSandbox(node("42"),input,"/"+old.id())).code());
        assertEquals("作品.txt",api.files.get(old.id()).name());assertEquals("旧内容",new String(api.files.get(old.id()).bytes(),StandardCharsets.UTF_8));assertEquals(2,api.files.size());
    }

    @Test void unreportedHashesAndWrongReadbackCannotReplaceOldContent()throws Exception {
        var api=new RemoteApi();api.omitHashes=true;api.brokenHash=true;var old=api.put("0","作品.txt","旧内容");var adapter=adapter(api,new Fixture());var input=Files.writeString(root.resolve("new.txt"),"新内容");
        assertEquals(CONFLICT,assertThrows(StorageProviderException.class,()->adapter.publishFromSandbox(node("42"),input,"/"+old.id())).code());assertTrue(api.files.containsKey(old.id()));assertEquals(1,api.downloads);
    }
    @Test void lostRenameReplyIsConfirmedWithoutReplayingTheWrite()throws Exception {
        var api=new RemoteApi();api.renameOnCollision=true;api.losePlacementReply=true;var old=api.put("0","作品.txt","旧内容");var adapter=adapter(api,new Fixture());var input=Files.writeString(root.resolve("new.txt"),"新内容");
        String uploaded=adapter.publishFromSandbox(node("42"),input,"/"+old.id());assertFalse(api.files.containsKey(old.id()));assertEquals("作品.txt",api.files.get(uploaded.substring(1)).name());assertEquals(2,api.calls.get("/1/clouddrive/file/rename"));
    }

    // ===== FIX-01 复核七轮组1：夸克接入 downloadExclusive 共享暂存额度（真实临时文件、实测峰值）=====
    @Test void exclusiveDownloadEnforcesAtomicSharedBudgetParallelismCancelAndCleanupDebt()throws Exception {
        Path stagingDir=Files.createDirectories(root.resolve("quark-staging"));
        var releaseFails=new java.util.concurrent.atomic.AtomicBoolean(false);
        var stagingCreated=new AtomicInteger();
        var cacheLoads=new AtomicInteger();
        var tempService=new TemporaryFileService(){
            @Override public Path createStagingFile(){
                stagingCreated.incrementAndGet();
                try{return Files.createTempFile(stagingDir,"stage-",".tmp");}
                catch(IOException e){throw new IllegalStateException(e);}
            }
            @Override public Path createWorkspaceFile(UUID id,String name){return createStagingFile();}
            @Override public CleanupResult releaseFile(Path path){
                if(releaseFails.get())return new CleanupResult(0,1,0);
                try{Files.deleteIfExists(path);return new CleanupResult(1,0,0);}
                catch(IOException e){return new CleanupResult(0,1,0);}
            }
            @Override public CleanupResult releaseWorkspace(UUID id){return new CleanupResult(0,0,0);}
        };
        var cache=new FileContentCache(){
            @Override public boolean isEnabled(){return true;}
            @Override public Path acquire(ContentIdentity identity,ContentLoader loader){
                cacheLoads.incrementAndGet();
                throw new AssertionError("downloadExclusive 不得走文件缓存底本");
            }
        };
        StoragePluginServices services=new StoragePluginServices(
                v->Optional.of(new PipelineResolvedSecret(){boolean closed;public byte[] copyBytes(){return "__pus=test-session".getBytes(StandardCharsets.UTF_8);}public boolean isClosed(){return closed;}public void close(){closed=true;}}),
                tempService,cache,(n,f,b,a)->true);
        java.util.function.Supplier<Long> diskBytes=()->{
            try(var s=Files.list(stagingDir)){long total=0;for(var p:s.toList())if(Files.isRegularFile(p))total+=Files.size(p);return total;}
            catch(IOException e){throw new UncheckedIOException(e);}
        };

        var api=new RemoteApi();
        String sixty="a".repeat(60),forty="b".repeat(40);
        var fileA=api.put("0","a.txt",sixty);
        var fileB=api.put("0","b.txt",sixty);
        var fileP1=api.put("0","p1.txt",forty);
        var fileP2=api.put("0","p2.txt",forty);

        var adapter=new QuarkStorage(new QuarkRuntime(new QuarkClient(api),Duration.ZERO),(uri,cookie,target,size)->{
            var match=api.files.get(uri.getPath().substring(1));
            try{Files.write(target,match.bytes());}catch(IOException e){throw new IllegalStateException(e);}
        }).createAdapter(services);
        var node42=node("42");

        // 1) 总预算 100B：A 持 60B，B 大小未知（size=null）与扫描报 20B（实际 60B）均在取票/落盘前原子拒绝，实测峰值恰 60B。
        var sharedRemaining=new java.util.concurrent.atomic.AtomicLong(100);
        java.util.function.BiFunction<java.util.concurrent.atomic.AtomicLong,Long,Boolean> reserveFor=(acc,target)->{
            long cur=acc.get();if(target<=cur)return true;
            long delta=target-cur;
            while(true){long rem=sharedRemaining.get();if(delta>rem)return false;if(sharedRemaining.compareAndSet(rem,rem-delta)){acc.set(target);return true;}}
        };
        var accA=new java.util.concurrent.atomic.AtomicLong(0);
        var stagedA=adapter.downloadExclusive(node42,VfsFile.builder().remotePath("/"+fileA.id()).size(60L).build(),
                "t-a",t->reserveFor.apply(accA,t),null);
        assertEquals(60L,diskBytes.get());
        assertEquals(1,stagingCreated.get());
        int downloadsBeforeB=api.downloads;

        // B 大小未知（实际 60B）
        var accB1=new java.util.concurrent.atomic.AtomicLong(0);
        assertEquals(FILE_TOO_LARGE,assertThrows(StorageProviderException.class,()->adapter.downloadExclusive(
                node42,VfsFile.builder().remotePath("/"+fileB.id()).build(),"t-b1",t->reserveFor.apply(accB1,t),null)).code());
        assertEquals(60L,diskBytes.get(),"大小未知 B 拒绝时零写盘，实测峰值保持 60B");
        assertEquals(downloadsBeforeB,api.downloads,"拒绝发生在取下载票之前");

        // B 扫描报 20B（已预留 20，剩 20），实际 60B
        var accB2=new java.util.concurrent.atomic.AtomicLong(0);
        assertTrue(reserveFor.apply(accB2,20L));
        assertEquals(FILE_TOO_LARGE,assertThrows(StorageProviderException.class,()->adapter.downloadExclusive(
                node42,VfsFile.builder().remotePath("/"+fileB.id()).size(20L).build(),"t-b2",t->reserveFor.apply(accB2,t),null)).code());
        assertEquals(60L,diskBytes.get(),"扫描报小 B 拒绝时零写盘，实测峰值保持 60B");
        sharedRemaining.addAndGet(accB2.get());
        assertTrue(tempService.releaseFile(stagedA).complete());
        sharedRemaining.addAndGet(accA.get());
        assertEquals(0L,diskBytes.get());
        assertEquals(100L,sharedRemaining.get());

        // 2) 两件各 40B 并行下载（不同账号避免单账号锁串行，门闩同步验证真正重叠），合计峰值 80B ≤ 100B，一件一份。
        var bothInFlight=new java.util.concurrent.CountDownLatch(2);
        var api2=new RemoteApi();api2.account="43";
        var p2On43=api2.put("0","p2.txt",forty);
        var parallelDownloader=new QuarkDownload.Downloader(){
            @Override public void download(URI source,String cookie,Path target,long size){
                bothInFlight.countDown();
                try{
                    if(!bothInFlight.await(10,java.util.concurrent.TimeUnit.SECONDS))throw new AssertionError("夸克两件未真正并行");
                    Files.write(target,forty.getBytes(StandardCharsets.UTF_8));
                }catch(Exception e){throw new IllegalStateException(e);}
            }
        };
        var par1=new QuarkStorage(new QuarkRuntime(new QuarkClient(api),Duration.ZERO),parallelDownloader).createAdapter(services);
        var par2=new QuarkStorage(new QuarkRuntime(new QuarkClient(api2),Duration.ZERO),parallelDownloader).createAdapter(services);
        var pool=java.util.concurrent.Executors.newFixedThreadPool(2);
        try{
            var a1=new java.util.concurrent.atomic.AtomicLong(0);var a2=new java.util.concurrent.atomic.AtomicLong(0);
            var f1=pool.submit(()->par1.downloadExclusive(node42,VfsFile.builder().remotePath("/"+fileP1.id()).build(),"p1",t->reserveFor.apply(a1,t),null));
            var f2=pool.submit(()->par2.downloadExclusive(node("43"),VfsFile.builder().remotePath("/"+p2On43.id()).build(),"p2",t->reserveFor.apply(a2,t),null));
            var s1=f1.get(10,java.util.concurrent.TimeUnit.SECONDS);
            var s2=f2.get(10,java.util.concurrent.TimeUnit.SECONDS);
            assertEquals(0,bothInFlight.getCount(),"两件夸克必须真正并行");
            assertEquals(80L,diskBytes.get(),"并行合计占盘 80B ≤ 100B");
            assertTrue(tempService.releaseFile(s1).complete());
            assertTrue(tempService.releaseFile(s2).complete());
            sharedRemaining.addAndGet(a1.get()+a2.get());
        }finally{pool.shutdownNow();}
        assertEquals(0L,diskBytes.get());

        // 3) 部分写入后取消 → 清理部分副本且原样上抛取消异常；4) 删除失败 → 欠账恰上报一次且保留副本待重试。
        var partialWritten=new java.util.concurrent.atomic.AtomicBoolean(false);
        var partialAdapter=new QuarkStorage(new QuarkRuntime(new QuarkClient(api),Duration.ZERO),new QuarkDownload.Downloader(){
            @Override public void download(URI source,String cookie,Path target,long size){throw new AssertionError();}
            @Override public void download(URI source,String cookie,Path target,long size,Runnable cancellation){
                try{Files.write(target,sixty.substring(0,20).getBytes(StandardCharsets.UTF_8));}catch(IOException e){throw new IllegalStateException(e);}
                partialWritten.set(true);
                if(cancellation!=null)cancellation.run();
            }
        }).createAdapter(services);
        var cancelDebt=new ArrayList<Path>();
        assertThrows(java.util.concurrent.CancellationException.class,()->partialAdapter.downloadExclusive(
                node42,VfsFile.builder().remotePath("/"+fileA.id()).build(),"t-cancel",bytes->true,cancelDebt::add,
                ()->{if(partialWritten.get())throw new java.util.concurrent.CancellationException("夸克部分写入取消");}));
        assertTrue(partialWritten.get(),"必须先发生部分写入再取消");
        assertTrue(cancelDebt.isEmpty());
        assertEquals(0L,diskBytes.get(),"部分写入取消后零残留");

        partialWritten.set(false);
        releaseFails.set(true);
        var failedDebt=new ArrayList<Path>();
        assertThrows(java.util.concurrent.CancellationException.class,()->partialAdapter.downloadExclusive(
                node42,VfsFile.builder().remotePath("/"+fileA.id()).build(),"t-debt",bytes->true,failedDebt::add,
                ()->{if(partialWritten.get())throw new java.util.concurrent.CancellationException("夸克清理失败欠账");}));
        assertTrue(partialWritten.get(),"必须先发生部分写入再触发取消与清理失败");
        assertEquals(1,failedDebt.size(),"删除失败时欠账路径恰上报一次");
        assertTrue(Files.exists(failedDebt.get(0)),"失败副本留在暂存区待重试回收");
        assertEquals(20L,Files.size(failedDebt.get(0)),"暂存区保留真实部分写入字节");
        releaseFails.set(false);
        assertTrue(tempService.releaseFile(failedDebt.get(0)).complete());
        assertEquals(0L,diskBytes.get());
        assertEquals(0,cacheLoads.get(),"受限路径全程不经过文件缓存底本");
    }

}
