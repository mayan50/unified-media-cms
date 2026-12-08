package com.unifiedmedia.cms.plugins.storage115;

import com.unifiedmedia.cms.pipeline.core.*;
import com.unifiedmedia.cms.storage.spi.StorageProviderException;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;
import java.nio.file.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.time.*;
import java.util.*;
import java.util.concurrent.*;
import static org.junit.jupiter.api.Assertions.*;
import static com.unifiedmedia.cms.storage.spi.StorageProviderException.Code.*;

class Cloud115WriteTest {
 @TempDir Path root;
 record Remote(String id,String parent,String name,boolean directory,long size,String hash,byte[] bytes){}
 final class RemoteApi implements Cloud115Client.Transport {
  final Map<String,Remote> files=new LinkedHashMap<>();long sequence=100;int uploads,deletes,lists,details,renames,downloadTickets,readbackBytes;boolean largePost,failDetails,omitDetailDigest,corruptDetailDigest,omitUploadReceipt;
  Remote put(String parent,String name,byte[] bytes)throws Exception {String id=Long.toString(++sequence);var value=new Remote(id,parent,name,false,bytes.length,HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-1").digest(bytes)),bytes);files.put(id,value);return value;}
  public Cloud115Client.Reply send(String method,URI uri,Map<String,String> headers,String body){
   try {
    var form=new HashMap<String,String>();String query=method.equals("POST")?body:uri.getRawQuery();if(query!=null)for(String field:query.split("&")){var pair=field.split("=",2);form.put(URLDecoder.decode(pair[0],StandardCharsets.UTF_8),URLDecoder.decode(pair[1],StandardCharsets.UTF_8));}
    Object response;String endpoint=uri.getPath();
    if(endpoint.equals("/files")){lists++;
     String parent=form.get("cid");var rows=files.values().stream().filter(f->f.parent().equals(parent)).map(f->f.directory()?Map.of("cid",f.id(),"pid",parent,"n",f.name()):Map.of("fid",f.id(),"cid",parent,"n",f.name(),"s",f.size(),"sha",f.hash(),"pc","fixturepick","t",123456)).toList();
     response=Map.of("state",true,"count",rows.size(),"offset",0,"path",List.of(Map.of("cid",parent)),"data",rows);
    }else if(endpoint.equals("/files/add")){
     String id=Long.toString(++sequence);files.put(id,new Remote(id,form.get("pid"),form.get("cname"),true,0,"",null));response=Map.of("state",true);
    }else if(endpoint.equals("/files/get_info")){details++;
     if(failDetails)throw new StorageProviderException(UNAVAILABLE);
     var f=files.get(form.get("file_id"));response=f==null?Map.of("state",false,"errno",20018):Map.of("state",true,"data",List.of(Map.of("file_id",f.id(),"file_name",f.name(),"parent_id",f.parent(),"file_size",f.size(),"sha1",omitDetailDigest?"":corruptDetailDigest?"0".repeat(40):f.hash(),"pick_code","fixturepick")));
    }else if(endpoint.endsWith("sampleinitupload.php"))response=Map.of("state",true,"testParent",form.get("target").substring(4));
    else if(endpoint.equals("/rb/delete")){files.remove(form.get("fid"));deletes++;response=Map.of("state",true);}
    else if(endpoint.equals("/files/batch_rename")){renames++;
     var field=form.entrySet().iterator().next();String id=field.getKey().replace("files_new_name[","").replace("]","");var old=files.get(id);files.put(id,new Remote(id,old.parent(),field.getValue(),old.directory(),old.size(),old.hash(),old.bytes()));response=Map.of("state",true);
    }else if(endpoint.equals("/files/download")){
     downloadTickets++;largePost=method.equals("POST")&&form.containsKey("data")&&!form.containsKey("pickcode");
     if(!omitDetailDigest)throw new StorageProviderException(UNAVAILABLE);
     response=Map.of("state",true,"file_url","https://download.115.com/fixture");
    }
    else throw new AssertionError("Unexpected protocol endpoint");
    return Cloud115StorageTest.Fake.reply(response);
   }catch(StorageProviderException known){throw known;}catch(Exception failure){throw new AssertionError(failure);}
  }
 }
 StorageAdapter adapter(RemoteApi api){
  var fixture=new Cloud115StorageTest();fixture.root=root;
  return new Cloud115Storage(new Cloud115Runtime(new Cloud115Client(api),new AccountRequests(Clock.systemUTC(),Duration.ZERO)),(u,c,p,s,a)->{
   try{
    byte[] bytes=api.files.values().stream().filter(f->!f.directory()).findFirst().orElseThrow().bytes();
    Files.write(p,bytes);api.readbackBytes+=bytes.length;
   }catch(java.io.IOException failure){throw new java.io.UncheckedIOException(failure);}
  },(ticket,path,name)->{
   try{api.uploads++;var saved=api.put(ticket.path("testParent").asText(),name,Files.readAllBytes(path));return Cloud115Client.JSON.valueToTree(api.omitUploadReceipt?Map.of("state",true):Map.of("state",true,"file_id",saved.id()));}catch(Exception e){throw new AssertionError(e);}
  }).createAdapter(fixture.services());
 }
 @Test void metadataUploadWithAnObjectIdDoesNotRelistTheDirectory() throws Exception {
  var api = new RemoteApi();
  var adapter = adapter(api);
  var file = Files.writeString(root.resolve("sidecar.json"), "{\"title\":\"样本\"}");

  assertEquals("/101", adapter.publishFromSandbox(Cloud115StorageTest.node(), file, "/work.json"));
  assertEquals(1, api.lists, "只在上传前核对目录");
  assertEquals(1, api.uploads);
  assertEquals(1, api.details, "只按回执 ID 核对新对象");
 }
 @Test void metadataUploadWithoutAnObjectIdStillReconcilesByDirectory() throws Exception {
  var api = new RemoteApi();
  api.omitUploadReceipt = true;
  var adapter = adapter(api);
  var file = Files.writeString(root.resolve("sidecar.json"), "{\"title\":\"样本\"}");

  assertEquals("/101", adapter.publishFromSandbox(Cloud115StorageTest.node(), file, "/work.json"));
  assertEquals(2, api.lists, "缺少对象 ID 时，上传后再对账目录");
  assertEquals(1, api.uploads);
  assertEquals(1, api.details);
 }
 @Test void metadataUploadDoesNotAcceptAMismatchedDigestFromTheReceiptObject() throws Exception {
  var api = new RemoteApi();
  api.corruptDetailDigest = true;
  var adapter = adapter(api);
  var file = Files.writeString(root.resolve("sidecar.json"), "{\"title\":\"样本\"}");

  var error = assertThrows(StorageProviderException.class,
          () -> adapter.publishFromSandbox(Cloud115StorageTest.node(), file, "/work.json"));
  assertEquals(CONFLICT, error.code());
  assertEquals(StorageProviderException.Operation.VERIFY_TARGET, error.operation());
  assertEquals(1, api.uploads);
 }
 @Test void creationReplacementAndRestorationReturnCanonicalIdsAndPreserveDisplayNames()throws Exception {
  var api=new RemoteApi();var adapter=adapter(api);var node=Cloud115StorageTest.node();Path file=Files.writeString(root.resolve("input.txt"),"第一版");
  String first=adapter.publishFromSandbox(node,file,"/目录/子目录/作品.txt");assertTrue(first.matches("/[0-9]+/[0-9]+/[0-9]+"));assertEquals(first,adapter.canonicalPath(node,"/目录/子目录/作品.txt"));
  assertEquals(first,adapter.publishFromSandbox(node,file,"/目录/子目录/作品.txt"));assertEquals(1,api.uploads);
  Files.writeString(file,"第二版");String replaced=adapter.publishFromSandbox(node,file,first);assertNotEquals(first,replaced);assertFalse(adapter.exists(node,first));assertEquals(1,api.deletes);
  adapter.delete(node,replaced);String restored=adapter.publishFromSandbox(node,file,replaced,"作品.txt");assertNotEquals(replaced,restored);assertEquals("作品.txt",adapter.listFiles(node,restored).get(0).getFileName());
 }
 @Test void uploaderObjectIdIsAvailableBeforeFallibleProviderConfirmation()throws Exception {
  var api=new RemoteApi();
  var adapter=adapter(api);
  var node=Cloud115StorageTest.node();
  var file=Files.writeString(root.resolve("input.txt"),"第一章");
  api.failDetails=true;
  var receipts=new ArrayList<String>();
  String locator=adapter.publishWithLocator(node,file,"/作品.txt",receipts::add);
  assertEquals(List.of(locator),receipts);
  assertEquals(0,api.details);
  assertEquals(UNAVAILABLE,assertThrows(StorageProviderException.class,
          ()->adapter.verifyContent(node,locator,file)).code());
  api.failDetails=false;
  assertTrue(adapter.verifyContent(node,locator,file).orElseThrow());
  assertEquals(1,api.uploads);
  assertEquals(0,api.downloadTickets);
 }
 @Test void missingLiveDigestLeavesFullReadbackAvailable()throws Exception {
  var api=new RemoteApi();
  api.omitDetailDigest=true;
  var adapter=adapter(api);
  var node=Cloud115StorageTest.node();
  var file=Files.writeString(root.resolve("input.txt"),"保留全量校验");
  String locator=adapter.publishWithLocator(node,file,"/作品.txt",ignored->{});
  assertEquals(Optional.empty(),adapter.verifyContent(node,locator,file));
  var downloaded=adapter.downloadToSandbox(node,VfsFile.builder().remotePath(locator).build(),"verify");
  assertArrayEquals(Files.readAllBytes(file),Files.readAllBytes(downloaded));
  assertEquals(1,api.downloadTickets);
  assertEquals(Files.size(file),api.readbackBytes);
 }
 @Test void duplicateNamesAndChangedSourceAreRejectedBeforeMutation()throws Exception {
  var api=new RemoteApi();var first=api.put("0","同名.txt",new byte[]{1});api.put("0","同名.txt",new byte[]{2});var adapter=adapter(api);var node=Cloud115StorageTest.node();
  assertEquals(CONFLICT,assertThrows(StorageProviderException.class,()->adapter.publishFromSandbox(node,Files.write(root.resolve("input"),new byte[]{3}),"/同名.txt")).code());assertEquals(0,api.uploads);
  String source="/"+first.id();var revision=adapter.sourceRevision(node,source);adapter.rename(node,source,"已更改.txt");
  assertEquals(CONFLICT,assertThrows(StorageProviderException.class,()->adapter.deleteSource(node,source,revision)).code());assertEquals(0,api.deletes);assertTrue(adapter.exists(node,source));
 }
 @Test void largeFileUsesEncryptedTicketRequestInsteadOfLocalSizeRejection()throws Exception {
  var api=new RemoteApi();var entry=api.put("0","large.bin",new byte[]{1});api.files.put(entry.id(),new Remote(entry.id(),"0",entry.name(),false,201L*1024*1024,entry.hash(),entry.bytes()));
  var adapter=adapter(api);var node=Cloud115StorageTest.node();var failure=assertThrows(StorageProviderException.class,()->adapter.downloadToSandbox(node,VfsFile.builder().remotePath("/"+entry.id()).build(),"large"));
  assertEquals(UNAVAILABLE,failure.code());assertTrue(api.largePost);
 }
 @Test void versionedRenameReusesAncestorsChecksFreshTargetAndReturnsStableAddress()throws Exception {
  var api=new RemoteApi();api.files.put("42",new Remote("42","0","目录",true,0,"",null));var file=api.put("42","原名.txt",new byte[]{1});
  var adapter=adapter(api);var node=Cloud115StorageTest.node();String path="/42/"+file.id();adapter.listFiles(node,"/42");var revision=adapter.sourceRevision(node,path);int lists=api.lists,details=api.details;
  assertEquals(path,adapter.renameSourceAndGetPath(node,"/目录/原名.txt","/目录/新名.txt",revision));assertEquals(lists+1,api.lists);assertEquals(details+1,api.details);assertEquals(1,api.renames);assertEquals("新名.txt",api.files.get(file.id()).name());
 }
 @Test void cachedDirectoryCannotHideNewRenameCollisionAndDeleteDoesNotReloadAncestors()throws Exception {
  var api=new RemoteApi();var file=api.put("0","原名.txt",new byte[]{1});var adapter=adapter(api);var node=Cloud115StorageTest.node();String path="/"+file.id();adapter.listFiles(node,"/");var revision=adapter.sourceRevision(node,path);
  api.put("0","冲突.txt",new byte[]{2});assertEquals(CONFLICT,assertThrows(StorageProviderException.class,()->adapter.renameSourceAndGetPath(node,path,"/冲突.txt",revision)).code());assertEquals(0,api.renames);
  adapter.listFiles(node,"/");var deletionRevision=adapter.sourceRevision(node,path);int lists=api.lists,details=api.details;adapter.deleteSource(node,path,deletionRevision);assertEquals(lists,api.lists);assertEquals(details+1,api.details);assertEquals(1,api.deletes);
 }
 /** 2026-11-23 修复轮：受控提供方计数——一次发布的请求构成（列目录/取票/上传/回读）。
  *  发布自身：列目录（解析父目录+按新 ID 确认）＋1 次上传＋get_info 确认；
  *  发布后的凭据核对：确切对象实时 get_info 一次，不取下载票、不回读字节，
  *  替代执行器上传后的全量 CDN 回读（请求数与字节差在执行器侧测试单独报告）。 */
 @Test void receiptVerificationCountsProviderRequestsPerPublication()throws Exception {
  var api=new RemoteApi();var adapter=adapter(api);var node=Cloud115StorageTest.node();
  Path file=Files.writeString(root.resolve("receipt-input.txt"),"第一章 凭据核对。");
  int listsBefore=api.lists,detailsBefore=api.details;
  String published=adapter.publishFromSandbox(node,file,"/作品/正文.txt");
  assertEquals(1,api.uploads,"发布恰好一次上传");assertTrue(api.lists-listsBefore>=1,"发布含列目录（父目录解析/按新 ID 确认）");assertTrue(api.details-detailsBefore>=1,"发布含 get_info 确认");
  // 发布后的实时核对：数字 ID 定位器直查 get_info（祖先目录保留缓存），0 次重复列目录、
  // 0 次上传、0 次取票、0 字节回读（FIX-01 复核七轮消除发布后重复列目录）。
  int listsAfter=api.lists,uploadsAfter=api.uploads;
  assertTrue(adapter.verifyContent(node,published,file).orElseThrow(),"确切对象实时核对与同一份输入一致");
  assertEquals(detailsBefore+2,api.details,"发布+核对共两次 get_info");
  assertEquals(listsAfter,api.lists,"凭据核对凭定位器直查 get_info，不再重复逐级列目录");
  assertEquals(uploadsAfter,api.uploads,"凭据核对不重复上传");
 }

 /** FIX-01 复核七轮组2：115 单文件完整整理（来源读取＋封面发布＋原件复制发布）全链路模拟传输计数审计。
  *  验证已消除三类重复目录请求：
  *  1) downloadExclusive 定位数字 ID 文件时直查 get_info，不重扫来源目录全部兄弟项；
  *  2) publish 仅失效目标父目录缓存，不再清空全账号祖先与来源目录缓存；
  *  3) verifyContent 凭发布返回的数字 ID 定位器直查 get_info，0 次重复列目录。 */
 @Test void singleFileOrganizeRequestCountAuditEliminatesDuplicateListings()throws Exception {
  var api=new RemoteApi();
  // 构造两级来源目录 /10(Books)/101(novel.txt)（附带兄弟文件）与两级输出目录 /20(Output)/21(Work)
  api.files.put("10",new Remote("10","0","Books",true,0,"",null));
  var source=api.put("10","novel.txt","第一章 115 整理请求计数审计正文。".getBytes(StandardCharsets.UTF_8));
  api.put("10","sibling.txt","兄弟文件".getBytes(StandardCharsets.UTF_8));
  api.files.put("20",new Remote("20","0","Output",true,0,"",null));
  api.files.put("21",new Remote("21","20","Work",true,0,"",null));
  var initUploads=new java.util.concurrent.atomic.AtomicInteger();
  var listByCid=new java.util.concurrent.ConcurrentHashMap<String,Integer>();
  Cloud115Client.Transport audited=(method,uri,headers,body)->{
   if(uri.getPath().equals("/files")){
    String q=uri.getRawQuery()==null?"":uri.getRawQuery();
    for(String p:q.split("&"))if(p.startsWith("cid="))listByCid.merge(p.substring(4),1,Integer::sum);
   }
   if(uri.getPath().endsWith("sampleinitupload.php"))initUploads.incrementAndGet();
   if(uri.getPath().equals("/files/download")){
    api.downloadTickets++;
    return Cloud115StorageTest.Fake.reply(Map.of("state",true,"file_url","https://download.115.com/fixture"));
   }
   return api.send(method,uri,headers,body);
  };
  var fixture=new Cloud115StorageTest();fixture.root=root;
  var adapter=new Cloud115Storage(new Cloud115Runtime(new Cloud115Client(audited),new AccountRequests(Clock.systemUTC(),Duration.ZERO)),
          (u,c,p,s,a)->{try{Files.write(p,source.bytes());}catch(Exception e){throw new IllegalStateException(e);}},
          (ticket,path,name)->{try{api.uploads++;var saved=api.put(ticket.path("testParent").asText(),name,Files.readAllBytes(path));return Cloud115Client.JSON.valueToTree(Map.of("state",true,"file_id",saved.id()));}catch(Exception e){throw new AssertionError(e);}})
          .createAdapter(fixture.services());
  var node=Cloud115StorageTest.node();
  // 1) 来源读取（downloadExclusive on /10/<id>）
  var staged=adapter.downloadExclusive(node,VfsFile.builder().storageNodeId(node.getId()).providerType("CLOUD115")
          .remotePath("/10/"+source.id()).fileName("novel.txt").size(source.size()).build(),"t-read",bytes->true,null);
  assertArrayEquals(source.bytes(),Files.readAllBytes(staged));
  assertEquals(0,listByCid.getOrDefault("10",0),"数字 ID 来源下载不得重扫来源目录（cid=10 零次列举）");
  assertEquals(1,listByCid.getOrDefault("0",0),"仅解析父目录 /10 时列根目录 1 次");
  assertEquals(1,api.details,"来源读取恰 1 次 get_info");
  assertEquals(1,api.downloadTickets,"来源读取恰 1 次下载取票");

  // 2) 发布封面（canonicalPath → exists → publishWithLocator → verifyContent）
  Path coverFile=Files.write(root.resolve("cover.png"),"PNG-COVER-BYTES".getBytes(StandardCharsets.UTF_8));
  String coverDest=adapter.canonicalPath(node,"/Output/Work/cover.png");
  assertFalse(adapter.exists(node,coverDest));
  String coverLocator=adapter.publishWithLocator(node,coverFile,coverDest,id->{});
  assertTrue(adapter.verifyContent(node,coverLocator,coverFile).orElseThrow());

  // 3) 发布原件 COPY（canonicalPath → exists → publishWithLocator → verifyContent）
  String copyDest=adapter.canonicalPath(node,"/Output/Work/novel.txt");
  assertFalse(adapter.exists(node,copyDest));
  String copyLocator=adapter.publishWithLocator(node,staged,copyDest,id->{});
  assertTrue(adapter.verifyContent(node,copyLocator,staged).orElseThrow());

  // 审计汇总断言：根目录 cid=0 与输出上级 cid=20 全程各只列 1 次；来源目录 cid=10 零次；
  // 目标父目录 cid=21 仅 canonicalPath+每次发布前 fresh 冲突检查（共 4 次，核对 0 次）；
  // get_info 共 3 次（读 1＋封面核对 1＋原件核对 1），取票 1 次，初始化上传 2 次，上传 2 次，回读字节 0。
  assertEquals(1,listByCid.getOrDefault("0",0),"根目录缓存跨发布保留，全程恰 1 次");
  assertEquals(1,listByCid.getOrDefault("20",0),"输出上级目录缓存跨发布保留，全程恰 1 次");
  assertEquals(0,listByCid.getOrDefault("10",0),"来源目录全程 0 次重扫");
  assertEquals(4,listByCid.getOrDefault("21",0),"目标父目录仅首次解析与发布前 fresh 检查（核对 0 次）");
  assertEquals(3,api.details,"get_info 全程恰 3 次（读 1＋两件核对各 1）");
  assertEquals(1,api.downloadTickets,"下载取票恰 1 次（发布核对 0 取票）");
  assertEquals(2,initUploads.get(),"sampleinitupload 恰 2 次");
  assertEquals(2,api.uploads,"OSS 上传恰 2 次");
  assertEquals(0,api.readbackBytes,"发布核对零回读字节");
 }
 @Test void writeSequenceDoesNotHoldRequestLockWhileWaitingForCoalescedRead()throws Exception {
  var requests=new AccountRequests(Clock.systemUTC(),Duration.ZERO);var started=new CountDownLatch(1);var release=new CountDownLatch(1);var pool=Executors.newFixedThreadPool(2);
  try{
   var reader=pool.submit(()->requests.cached("directory",Duration.ofSeconds(30),()->{started.countDown();try{assertTrue(release.await(3,TimeUnit.SECONDS));}catch(InterruptedException e){throw new AssertionError(e);}return requests.request("account",()->"result");}));
   assertTrue(started.await(3,TimeUnit.SECONDS));var writer=pool.submit(()->requests.write("account",()->requests.cached("directory",Duration.ofSeconds(30),()->"duplicate")));
   release.countDown();assertEquals("result",reader.get(3,TimeUnit.SECONDS));assertEquals("result",writer.get(3,TimeUnit.SECONDS));
  }finally{pool.shutdownNow();}
 }
 @Test void coolingUntilExposesCooldownDeadlineForWriteGateWake(){
  // FIX-01 复核二轮：限频进入冷却后，写入闸门需要的解除时刻必须可查——
  // 无冷却返回 null（不安排定时唤醒），冷却中返回限频重试截止时刻。
  var now=Instant.parse("2026-01-01T00:00:00Z");
  var requests=new AccountRequests(Clock.fixed(now,ZoneOffset.UTC),Duration.ZERO);
  assertNull(requests.coolingUntil("account"));
  assertThrows(StorageProviderException.class,()->requests.request("account",()->{throw new StorageProviderException(RATE_LIMITED,90);}));
  assertEquals(now.plusSeconds(90),requests.coolingUntil("account"),"冷却解除时刻＝限频重试截止");
  assertTrue(requests.cooling("account"));
  assertNull(requests.coolingUntil("other"),"他账号不受牵连");
 }

 /** 可拨动时钟：冷却三态（未冷却／仍冷却／恰已到期）需要精确控制读取时刻。 */
 static final class MutableClock extends Clock {
  private volatile Instant now;
  MutableClock(Instant start){this.now=start;}
  @Override public ZoneId getZone(){return ZoneOffset.UTC;}
  @Override public Clock withZone(ZoneId zone){return this;}
  @Override public Instant instant(){return now;}
  void advance(Duration step){now=now.plus(step);}
 }

 @Test void writeGateFollowsRealCooldownSequenceAcrossExpiryAndAccounts()throws Exception {
  // FIX-01 复核四轮：115 冷却按实际插件返回值验收——冷却由真实
  // AccountRequests 限频路径进入（request 捕获 RATE_LIMITED,90 设置截止），
  // 全程经 Adapter 的 writeAdmissible／writeBlockedUntil 断言：
  //   未冷却→放行且无解除时刻（不安排定时唤醒）；
  //   真实限频→拒绝、解除时刻＝截止时刻，同账号第二节点同样受阻
  //   （账号级冷却），他账号不受牵连；
  //   第一次准入读到仍冷却（截止前一瞬）、时钟越过截止后的查询即已到期
  //   ——coolingUntil 归 null 且放行，写入件不挂队列、无需新提交或归还
  //   （修前 writeBlockedUntil 只会恒给时刻或恒给 null：恒给时刻则到期后
  //   永远排定时唤醒不复查放行为红，恒给 null 则冷却期无唤醒挂死为红）。
  var start=Instant.parse("2026-01-01T00:00:00Z");
  var clock=new MutableClock(start);
  var requests=new AccountRequests(clock,Duration.ZERO);
  var api=new RemoteApi();
  var fixture=new Cloud115StorageTest();fixture.root=root;
  var adapter=new Cloud115Storage(new Cloud115Runtime(new Cloud115Client(api),requests),
          (u,c,p,s,a)->{throw new AssertionError("本用例不下载");},
          (ticket,path,name)->{throw new AssertionError("本用例不上传");}).createAdapter(fixture.services());
  var node=Cloud115StorageTest.node();
  var sameAccount=new Cloud115StorageTest.Node(UUID.randomUUID(),node.getConfig());
  var otherAccount=new Cloud115StorageTest.Node(UUID.randomUUID(),
          Map.of("accountId","67890","cookie",Cloud115StorageTest.COOKIE));
  // 未冷却：放行且无解除时刻。
  assertTrue(adapter.writeAdmissible(node),"未冷却必须放行");
  assertNull(adapter.writeBlockedUntil(node),"未冷却无解除时刻（不排定时唤醒）");
  // 真实限频路径进入冷却（request 正常捕获 RATE_LIMITED,90）。
  assertThrows(StorageProviderException.class,
          ()->requests.request("12345",()->{throw new StorageProviderException(RATE_LIMITED,90);}));
  assertFalse(adapter.writeAdmissible(node),"仍冷却：写入闸门必须留队不占线程");
  assertEquals(start.plusSeconds(90),adapter.writeBlockedUntil(node),"解除时刻＝限频重试截止");
  assertFalse(adapter.writeAdmissible(sameAccount),"同账号第二节点同挂（账号级冷却）");
  assertEquals(start.plusSeconds(90),adapter.writeBlockedUntil(sameAccount));
  assertTrue(adapter.writeAdmissible(otherAccount),"他账号不受牵连");
  // 第一次准入读到仍冷却（截止前一瞬），时钟越过截止后的同一查询已到期。
  clock.advance(Duration.ofSeconds(89));
  assertFalse(adapter.writeAdmissible(node),"截止前一瞬仍冷却");
  assertEquals(start.plusSeconds(90),adapter.writeBlockedUntil(node));
  clock.advance(Duration.ofSeconds(2));
  assertNull(adapter.writeBlockedUntil(node),"到期即无解除时刻");
  assertTrue(adapter.writeAdmissible(node),"到期即放行：无需新提交或他人归还");
  assertTrue(adapter.writeAdmissible(sameAccount));
 }

 @Test void lostUploadReceiptReconcilesByAttemptTokenAndRejectsExternalSameContentFile()throws Exception {
  var api=new RemoteApi();
  var fixture=new Cloud115StorageTest();fixture.root=root;
  // 场景 A（立即对账）：服务端写入暂存名成功但客户端丢回执 → 凭专属 attemptToken 立即找回并改名为最终名
  var immediateAdapter=new Cloud115Storage(new Cloud115Runtime(new Cloud115Client(api),new AccountRequests(Clock.systemUTC(),Duration.ZERO)),
          (u,c,p,s,a)->{throw new AssertionError("本用例不下载");},
          (ticket,path,name)->{
           try{api.uploads++;api.put(ticket.path("testParent").asText(),name,Files.readAllBytes(path));}
           catch(Exception e){throw new AssertionError(e);}
           throw new StorageProviderException(UNAVAILABLE);
          }).createAdapter(fixture.services());
  var node=Cloud115StorageTest.node();
  Path file=Files.writeString(root.resolve("lost-receipt.txt"),"第一章 服务端写入成功但丢失回执。");
  var receipts=new ArrayList<String>();
  String tokenA="aaaa1111bbbb2222";
  String locator=immediateAdapter.publishWithAttemptToken(node,file,"/作品/师尊.txt",tokenA,receipts::add);
  assertTrue(locator.matches("/[0-9]+/[0-9]+"));
  assertEquals(List.of(locator),receipts,"立即对账后必须同步回传确切对象 ID");
  assertEquals(1,api.uploads,"只上传一次");
  assertEquals("师尊.txt",api.files.get(locator.substring(locator.lastIndexOf('/')+1)).name(),"最终文件名已定型");

  // 场景 B（跨重试因果对账）：上传落盘为暂存名后立即对账也失败，下次重试凭同一 attemptToken 找回、先落库 ID 再改名
  var api2=new RemoteApi();
  api2.files.put("20",new Remote("20","0","作品",true,0,"",null));
  String tokenB="cccc3333dddd4444";
  String stagedName=Cloud115Storage.Adapter.stagedUploadName("师尊.txt",tokenB);
  var landed=api2.put("20",stagedName,Files.readAllBytes(file));
  var retryAdapter=adapter(api2);
  var persistedBeforeRename=new ArrayList<String>();
  var recovered=retryAdapter.reconcileInterruptedUpload(node,"/作品/师尊.txt",file,tokenB,null,persistedBeforeRename::add);
  assertEquals(Optional.of("/20/"+landed.id()),recovered,"携带本次 attemptToken 的对象可被安全认领");
  assertEquals(List.of("/20/"+landed.id()),persistedBeforeRename,"找回暂存对象后必须先落库对象 ID");
  assertEquals("师尊.txt",api2.files.get(landed.id()).name(),"认领后自动改名为最终文件名");
  assertEquals(0,api2.uploads,"跨重试对账零重复上传");

  // 场景 C（对象 ID 已落库但改名失败）：优先按已保存的 confirmedLocator 找回同一对象并继续改名
  var api2b=new RemoteApi();
  api2b.files.put("21",new Remote("21","0","作品",true,0,"",null));
  String tokenC="cccc5555dddd6666";
  String stagedNameC=Cloud115Storage.Adapter.stagedUploadName("师尊.txt",tokenC);
  var landedC=api2b.put("21",stagedNameC,Files.readAllBytes(file));
  var confirmedAdapter=adapter(api2b);
  var recoveredC=confirmedAdapter.reconcileInterruptedUpload(node,"/作品/师尊.txt",file,tokenC,"/21/"+landedC.id(),null);
  assertEquals(Optional.of("/21/"+landedC.id()),recoveredC,"已保存对象 ID 且未改名时必须继续改名并复用同一对象");
  assertEquals("师尊.txt",api2b.files.get(landedC.id()).name(),"改名成功为最终文件名");
  assertEquals(0,api2b.uploads,"已保存对象 ID 续跑零重复上传");

  // 场景 D（外部操作写入同名同内容）：目录中只有别的操作写入的同名同内容文件，无本次 attemptToken → 必须拒绝
  var api3=new RemoteApi();
  api3.files.put("30",new Remote("30","0","作品",true,0,"",null));
  api3.put("30","师尊.txt",Files.readAllBytes(file));
  var externalAdapter=adapter(api3);
  assertEquals(Optional.empty(),externalAdapter.reconcileInterruptedUpload(node,"/作品/师尊.txt",file,"eeee5555ffff6666",null,null),
          "别的操作写入同名同内容文件不得凭时间窗口或内容一致被误认");
 }

 @Test void directoryLookupAndCreationFailuresTagProviderOperationPhase()throws Exception {
  var fixture=new Cloud115StorageTest();fixture.root=root;
  Cloud115Client.Transport failList=(method,uri,headers,body)->{
   if(uri.getPath().equals("/files"))throw new StorageProviderException(UNAVAILABLE);
   return Cloud115StorageTest.Fake.reply(Map.of("state",true));
  };
  var listAdapter=new Cloud115Storage(new Cloud115Runtime(new Cloud115Client(failList),new AccountRequests(Clock.systemUTC(),Duration.ZERO)),
          (u,c,p,s,a)->{},(t,p,n)->Cloud115Client.JSON.createObjectNode()).createAdapter(fixture.services());
  var listErr=assertThrows(StorageProviderException.class,
          ()->listAdapter.canonicalPath(Cloud115StorageTest.node(),"/目录/文件.txt"));
  assertEquals(StorageProviderException.Operation.CHECK_DIRECTORY,listErr.operation());

  Cloud115Client.Transport failMkdir=(method,uri,headers,body)->{
   if(uri.getPath().equals("/files"))return Cloud115StorageTest.Fake.reply(Map.of("state",true,"count",0,"offset",0,"path",List.of(Map.of("cid","0")),"data",List.of()));
   if(uri.getPath().equals("/files/add"))throw new StorageProviderException(UNAVAILABLE);
   return Cloud115StorageTest.Fake.reply(Map.of("state",true));
  };
  var mkdirAdapter=new Cloud115Storage(new Cloud115Runtime(new Cloud115Client(failMkdir),new AccountRequests(Clock.systemUTC(),Duration.ZERO)),
          (u,c,p,s,a)->{},(t,p,n)->Cloud115Client.JSON.createObjectNode()).createAdapter(fixture.services());
  Path file=Files.writeString(root.resolve("mkdir.txt"),"测试");
  var mkdirErr=assertThrows(StorageProviderException.class,
          ()->mkdirAdapter.publishWithLocator(Cloud115StorageTest.node(),file,"/新目录/测试.txt",ignored->{}));
  assertEquals(StorageProviderException.Operation.CREATE_DIRECTORY,mkdirErr.operation());
 }

 @Test void batchNewBookUploadUsesMkdirReceiptSkipsEmptyDirListAndUploadsDirectlyWithFinalName()throws Exception {
  var api=new RemoteApi();
  api.files.put("20",new Remote("20","0","Output",true,0,"",null));
  var listByCid=new ConcurrentHashMap<String,Integer>();
  var mkdirCalls=new java.util.concurrent.atomic.AtomicInteger();
  Cloud115Client.Transport receiptTransport=(method,uri,headers,body)->{
   if(uri.getPath().equals("/files")){
    String q=uri.getRawQuery()==null?"":uri.getRawQuery();
    for(String p:q.split("&"))if(p.startsWith("cid="))listByCid.merge(p.substring(4),1,Integer::sum);
    return api.send(method,uri,headers,body);
   }
   if(uri.getPath().equals("/files/add")){
    mkdirCalls.incrementAndGet();
    var form=new HashMap<String,String>();
    for(String field:body.split("&")){var pair=field.split("=",2);form.put(URLDecoder.decode(pair[0],StandardCharsets.UTF_8),URLDecoder.decode(pair[1],StandardCharsets.UTF_8));}
    String id=Long.toString(++api.sequence);
    api.files.put(id,new Remote(id,form.get("pid"),form.get("cname"),true,0,"",null));
    // 真实 115 /files/add 回执包含新目录 cid
    return Cloud115StorageTest.Fake.reply(Map.of("state",true,"cid",id,"cname",form.get("cname")));
   }
   return api.send(method,uri,headers,body);
  };
  var fixture=new Cloud115StorageTest();fixture.root=root;
  var adapter=new Cloud115Storage(new Cloud115Runtime(new Cloud115Client(receiptTransport),new AccountRequests(Clock.systemUTC(),Duration.ZERO)),
          (u,c,p,s,a)->{throw new AssertionError("本用例不下载");},
          (ticket,path,name)->{
           try{api.uploads++;var saved=api.put(ticket.path("testParent").asText(),name,Files.readAllBytes(path));return Cloud115Client.JSON.valueToTree(Map.of("state",true,"file_id",saved.id()));}
           catch(Exception e){throw new AssertionError(e);}
          }).createAdapter(fixture.services());
  var node=Cloud115StorageTest.node();

  // 第一本新书：解析根目录(0)+输出目录(20)各 1 次 → /files/add 拿 cid → 直接正式名上传 → get_info 核对
  Path book1=Files.writeString(root.resolve("book1.txt"),"第一章 第一本小TXT。");
  assertEquals(Optional.empty(),adapter.inspectExistingTarget(node,"/Output/新书一/正文.txt",book1));
  var receipts1=new ArrayList<String>();
  String loc1=adapter.publishWithAttemptToken(node,book1,"/Output/新书一/正文.txt","tok1111aaaa",receipts1::add);
  assertTrue(adapter.verifyContent(node,loc1,book1).orElseThrow());
  assertEquals(List.of(loc1),receipts1);
  assertEquals("正文.txt",api.files.get(loc1.substring(loc1.lastIndexOf('/')+1)).name());

  // 第二本新书：复用 /Output 列表缓存（0 次重扫），直接新建目录并正式名上传
  Path book2=Files.writeString(root.resolve("book2.txt"),"第一章 第二本小TXT。");
  assertEquals(Optional.empty(),adapter.inspectExistingTarget(node,"/Output/新书二/正文.txt",book2));
  String loc2=adapter.publishWithAttemptToken(node,book2,"/Output/新书二/正文.txt","tok2222bbbb",ignored->{});
  assertTrue(adapter.verifyContent(node,loc2,book2).orElseThrow());
  assertEquals("正文.txt",api.files.get(loc2.substring(loc2.lastIndexOf('/')+1)).name());

  assertEquals(1,listByCid.getOrDefault("0",0),"根目录全程仅列 1 次");
  assertEquals(1,listByCid.getOrDefault("20",0),"目标库根目录 /Output 全批仅列 1 次（mkdir 就地更新缓存不清空）");
  assertEquals(2,listByCid.size(),"两个新建空子目录均零次列举（仅 0 与 20）");
  assertEquals(2,mkdirCalls.get(),"两本新书各新建 1 次目录");
  assertEquals(0,api.renames,"新建空目录直接正式名上传，零次 batch_rename");
  assertEquals(2,api.uploads,"两本新书各上传 1 次");
  assertEquals(2,api.details,"两本新书各 get_info 核对 1 次");

  // 丢回执场景：新建目录直接正式名上传后丢回执，立即对账直接找回对象 ID 且零重传零改名
  var lostApi=new RemoteApi();
  lostApi.files.put("20",new Remote("20","0","Output",true,0,"",null));
  Cloud115Client.Transport lostReceiptTransport=(method,uri,headers,body)->{
   if(uri.getPath().equals("/files/add")){
    var form=new HashMap<String,String>();
    for(String field:body.split("&")){var pair=field.split("=",2);form.put(URLDecoder.decode(pair[0],StandardCharsets.UTF_8),URLDecoder.decode(pair[1],StandardCharsets.UTF_8));}
    String id=Long.toString(++lostApi.sequence);
    lostApi.files.put(id,new Remote(id,form.get("pid"),form.get("cname"),true,0,"",null));
    return Cloud115StorageTest.Fake.reply(Map.of("state",true,"cid",id,"cname",form.get("cname")));
   }
   return lostApi.send(method,uri,headers,body);
  };
  var lostAdapter=new Cloud115Storage(new Cloud115Runtime(new Cloud115Client(lostReceiptTransport),new AccountRequests(Clock.systemUTC(),Duration.ZERO)),
          (u,c,p,s,a)->{throw new AssertionError("本用例不下载");},
          (ticket,path,name)->{
           try{lostApi.uploads++;lostApi.put(ticket.path("testParent").asText(),name,Files.readAllBytes(path));}
           catch(Exception e){throw new AssertionError(e);}
           throw new StorageProviderException(UNAVAILABLE);
          }).createAdapter(fixture.services());
  var lostReceipts=new ArrayList<String>();
  String recovered=lostAdapter.publishWithAttemptToken(node,book1,"/Output/丢回执新书/正文.txt","tok3333cccc",lostReceipts::add);
  assertEquals(List.of(recovered),lostReceipts);
  assertEquals(1,lostApi.uploads,"丢回执立即对账零重传");
  assertEquals(0,lostApi.renames,"正式名上传丢回执无需改名");
  assertEquals("正文.txt",lostApi.files.get(recovered.substring(recovered.lastIndexOf('/')+1)).name());
 }

 @Test void rateLimitPolicyHonorsTrustedRetryAfterDistinguishesFailureTypesAndBoundsSlidingWindow()throws Exception {
  var start=Instant.parse("2026-01-01T00:00:00Z");
  var clock=new MutableClock(start);
  var requests=new AccountRequests(clock,Duration.ZERO);

  // 1) 非明确限流（超时/网络不可达、鉴权失效、无 Retry-After 的 403 拒绝）不得触发冷却
  assertThrows(StorageProviderException.class,()->requests.request("acc",()->{throw new StorageProviderException(UNAVAILABLE);}));
  assertThrows(StorageProviderException.class,()->requests.request("acc",()->{throw new StorageProviderException(AUTH_REQUIRED);}));
  assertThrows(StorageProviderException.class,()->requests.request("acc",()->{throw StorageProviderException.serviceRejected(403);}));
  assertFalse(requests.cooling("acc"),"超时、鉴权与无证据 403 不得触发账号冷却");

  // 2) 服务端明确返回可信 Retry-After=180s → 优先采用 180s；再恢复后遇到无 Retry-After 的限流（如 911）→ 采用缺省 60s 退避
  var rl1=assertThrows(StorageProviderException.class,()->requests.request("acc",()->{throw new StorageProviderException(RATE_LIMITED,180);}));
  assertEquals(180,rl1.retryAfterSeconds());
  assertEquals(start.plusSeconds(180),requests.coolingUntil("acc"));

  // 冷却到期后成功一次重置退避阶梯；再遇到无 Retry-After 的限流（如 911）→ 采用缺省 60s 退避
  clock.advance(Duration.ofSeconds(181));
  assertEquals("ok",requests.request("acc",()->"ok"));
  var rl2=assertThrows(StorageProviderException.class,()->requests.request("acc",()->{throw new StorageProviderException(RATE_LIMITED,0);}));
  assertEquals(60,rl2.retryAfterSeconds());
  assertEquals(start.plusSeconds(181+60),requests.coolingUntil("acc"));

  // 3) 滑动窗口策略（5 次/窗、最多 2 在途）对照固定间隔策略：验证最大在途并发=2、窗内不超 5 次且吞吐显著高于串行
  var sliding=new AccountRequests(Clock.systemUTC(),AccountRequests.RateLimitPolicy.slidingWindow(5,Duration.ofMillis(400),2));
  var inFlight=new java.util.concurrent.atomic.AtomicInteger();
  var maxObservedInFlight=new java.util.concurrent.atomic.AtomicInteger();
  var pool=Executors.newFixedThreadPool(4);
  try{
   long t0=System.nanoTime();
   var futures=new ArrayList<Future<String>>();
   for(int i=0;i<6;i++){
    futures.add(pool.submit(()->sliding.request("acc-slide",()->{
     int cur=inFlight.incrementAndGet();
     maxObservedInFlight.accumulateAndGet(cur,Math::max);
     try{Thread.sleep(45);}catch(InterruptedException e){Thread.currentThread().interrupt();}
     finally{inFlight.decrementAndGet();}
     return "done";
    })));
   }
   for(var f:futures)assertEquals("done",f.get(5,TimeUnit.SECONDS));
   long elapsedMs=(System.nanoTime()-t0)/1_000_000L;
   assertEquals(2,maxObservedInFlight.get(),"滑动窗口允许最多 2 个请求在途");
   assertTrue(elapsedMs>=350,"第 6 个请求必须等待首窗（400ms）滚动，不得超 5 次/窗，实际="+elapsedMs+"ms");
  }finally{pool.shutdownNow();}
 }
}
