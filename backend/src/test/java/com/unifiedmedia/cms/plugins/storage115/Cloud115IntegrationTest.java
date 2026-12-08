package com.unifiedmedia.cms.plugins.storage115;

import com.unifiedmedia.cms.entity.*;
import com.unifiedmedia.cms.repository.*;
import com.unifiedmedia.cms.pipeline.storage.*;
import com.unifiedmedia.cms.pipeline.core.*;
import com.unifiedmedia.cms.pipeline.spi.*;
import com.unifiedmedia.cms.security.resolve.*;
import com.unifiedmedia.cms.service.*;
import com.unifiedmedia.cms.storage.spi.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.context.*;
import org.springframework.test.context.support.AbstractTestExecutionListener;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.boot.test.web.server.LocalServerPort;
import java.sql.*;
import java.nio.file.*;
import java.nio.charset.StandardCharsets;
import java.time.*;
import java.util.*;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import static org.assertj.core.api.Assertions.*;
import static org.awaitility.Awaitility.await;

@SpringBootTest(classes=com.unifiedmedia.cms.UnifiedMediaCmsApplication.class,webEnvironment=SpringBootTest.WebEnvironment.RANDOM_PORT)
@DirtiesContext(classMode=DirtiesContext.ClassMode.AFTER_CLASS)
@TestExecutionListeners(listeners=Cloud115IntegrationTest.Cleanup.class,mergeMode=TestExecutionListeners.MergeMode.MERGE_WITH_DEFAULTS)
class Cloud115IntegrationTest {
 static final String ADMIN=System.getenv().getOrDefault("IT_ADMIN_URL","jdbc:postgresql://localhost:5432/postgres"),USER=System.getenv().getOrDefault("IT_ADMIN_USERNAME",System.getProperty("user.name")),PASSWORD=System.getenv().getOrDefault("IT_ADMIN_PASSWORD","");
 static final String DB="cloud115_it_"+UUID.randomUUID().toString().replace("-","").substring(0,10);
 static final Path ROOT,PLUGINS;
 static{try{ROOT=Files.createTempDirectory("cms-115-it-");PLUGINS=com.unifiedmedia.cms.plugin.PluginTestCatalog.stageBuiltPlugins(ROOT.resolve("plugins"));try(var c=DriverManager.getConnection(ADMIN,USER,PASSWORD);var s=c.createStatement()){s.execute("CREATE DATABASE "+DB);}Runtime.getRuntime().addShutdownHook(new Thread(Cloud115IntegrationTest::drop));}catch(Exception e){throw new ExceptionInInitializerError(e);}}
 @DynamicPropertySource static void properties(DynamicPropertyRegistry r){
  r.add("cms.plugin.dir",()->PLUGINS.toString());r.add("spring.datasource.url",()->ADMIN.substring(0,ADMIN.lastIndexOf('/')+1)+DB);r.add("spring.datasource.username",()->USER);r.add("spring.datasource.password",()->PASSWORD);
  r.add("server.address",()->"127.0.0.1");r.add("cms.security.secrets.master-key",()->Base64.getEncoder().encodeToString(new byte[32]));r.add("cms.content.root",()->ROOT.resolve("managed").toString());r.add("cms.resources.temporary-root",()->ROOT.resolve("temporary").toString());r.add("cms.organizer.automation-enabled",()->"false");r.add("cms.maintenance.enabled",()->"false");r.add("cms.conversions.refresh.enabled",()->"false");r.add("cms.covers.refresh.enabled",()->"false");
  r.add("cms.tools.root",()->ROOT.resolve("tools").toString());
 }
 static void drop(){try(var c=DriverManager.getConnection(ADMIN,USER,PASSWORD);var s=c.createStatement()){s.execute("DROP DATABASE IF EXISTS "+DB+" WITH (FORCE)");}catch(Exception ignored){}}
 public static class Cleanup extends AbstractTestExecutionListener{public int getOrder(){return 2500;}public void afterTestClass(TestContext context)throws Exception{drop();try(var paths=Files.walk(ROOT)){for(Path p:paths.sorted(Comparator.reverseOrder()).toList())Files.deleteIfExists(p);}}}
 @Autowired StorageService storage;@Autowired StorageLoginService logins;@Autowired StorageProviderRegistry providers;@Autowired StorageAdapterRegistry adapters;@Autowired StorageNodeRepository nodes;@Autowired StorageRoutingRepository routings;@Autowired JdbcTemplate jdbc;@Autowired TemporaryFileService temporary;
 @Autowired com.unifiedmedia.cms.product.ProductService products;
 @Autowired com.unifiedmedia.cms.product.BuiltInProductCatalog productCatalog;
 @Autowired com.unifiedmedia.cms.tools.PluginToolService tools;
 @LocalServerPort int port;
 static final String COOKIE="UID=12345_A1_fixture; CID=fixture; SEID=fixture";
 static final String NAME="《115测试》测试作者.txt";
 static final byte[] TEXT="书名：115测试\n作者：测试作者\n第一章\n从115读取小说，经过现有的整理流程保存到资料库。\n".getBytes(StandardCharsets.UTF_8);
 static String sha(){try{return HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-1").digest(TEXT));}catch(Exception e){throw new IllegalStateException(e);}}
 AtomicInteger reads=new AtomicInteger(),downloads=new AtomicInteger(),qrPolls=new AtomicInteger();
 AtomicInteger importHttpStatus=new AtomicInteger(),remoteRequests=new AtomicInteger();
 AtomicReference<Instant> remoteTime=new AtomicReference<>(Instant.now());
 final String fileId="1"+Long.toUnsignedString(UUID.randomUUID().getMostSignificantBits()).substring(0,12);
 static Object construct(Class<?> type,Class<?>[] parameterTypes,Object... args)throws Exception{var constructor=type.getDeclaredConstructor(parameterTypes);constructor.setAccessible(true);return constructor.newInstance(args);}
 static Object reply(ClassLoader loader,byte[] bytes)throws Exception{return construct(loader.loadClass("com.unifiedmedia.cms.plugins.storage115.Cloud115Client$Reply"),new Class<?>[]{int.class,Map.class,byte[].class},200,Map.of(),bytes);}
 @BeforeEach void controlledRemote(){
  var original=providers.capture().get("CLOUD115");assertThat(original).isNotNull();
  var loader=original.plugin().getClass().getClassLoader();
  java.lang.reflect.InvocationHandler api=(proxy,method,args)->{
   if(!method.getName().equals("send"))throw new AssertionError("Unexpected controlled 115 transport method: "+method.getName());
   remoteRequests.incrementAndGet();
   java.net.URI uri=(java.net.URI)args[1];
   if(uri.getPath().equals("/files")&&importHttpStatus.get()!=0)return construct(loader.loadClass("com.unifiedmedia.cms.plugins.storage115.Cloud115Client$Reply"),new Class<?>[]{int.class,Map.class,byte[].class},importHttpStatus.get(),Map.of("Retry-After",List.of("120")),new byte[0]);
   var query=new HashMap<String,String>();if(uri.getRawQuery()!=null)for(String value:uri.getRawQuery().split("&")){var pair=value.split("=",2);query.put(pair[0],pair.length>1?pair[1]:"");}
   Object response;
   if(uri.getPath().equals("/files/index_info")){response=Map.of("state",true,"data",Map.of("space_info",Map.of("all_total",Map.of("size",1000),"all_use",Map.of("size",200),"all_remain",Map.of("size",800))));}
   else if(uri.getPath().endsWith("/token/")){response=Map.of("state",true,"data",Map.of("uid","fixture-qrcode-123","time","1234","sign","fixture"));}
   else if(uri.getPath().endsWith("/qrcode")){return reply(loader,Base64.getDecoder().decode("iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAQAAAC1HAwCAAAAC0lEQVR42mP8/x8AAwMCAO+a8h8AAAAASUVORK5CYII="));}
   else if(uri.getPath().equals("/get/status/")){response=Map.of("state",true,"data",Map.of("status",Math.min(qrPolls.getAndIncrement(),2)));}
   else if(uri.getPath().endsWith("/login/qrcode/")){response=Map.of("state",true,"data",Map.of("cookie",Map.of("UID","12345_A1_fixture","CID","fixture","SEID","fixture")));}
   else if(uri.getPath().equals("/files")){reads.incrementAndGet();response=Map.of("state",true,"count",1,"offset",0,"path",List.of(Map.of("cid","0")),"data",List.of(Map.of("fid",fileId,"cid","0","n",NAME,"s",TEXT.length,"sha",sha(),"pc","fixturepick","t",123456)));}
   else if(uri.getPath().equals("/files/get_info"))response=Map.of("state",true,"data",List.of(Map.of("file_id",fileId,"file_name",NAME,"file_size",TEXT.length,"parent_id","0","sha1",sha(),"pick_code","fixturepick")));
   else if(uri.getPath().equals("/files/download"))response=Map.of("state",true,"file_url","https://download.115.com/fixture");
   else throw new AssertionError("Unexpected controlled 115 endpoint");
   try{return reply(loader,new com.fasterxml.jackson.databind.ObjectMapper().writeValueAsBytes(response));}catch(Exception e){throw new IllegalStateException(e);}
  };
  StorageProviderPlugin driver;
  try{
   Class<?> transport=loader.loadClass("com.unifiedmedia.cms.plugins.storage115.Cloud115Client$Transport"),client=loader.loadClass("com.unifiedmedia.cms.plugins.storage115.Cloud115Client"),requests=loader.loadClass("com.unifiedmedia.cms.plugins.storage115.AccountRequests"),runtime=loader.loadClass("com.unifiedmedia.cms.plugins.storage115.Cloud115Runtime"),download=loader.loadClass("com.unifiedmedia.cms.plugins.storage115.Cloud115Download$Downloader"),provider=original.plugin().getClass();
   Object transportProxy=java.lang.reflect.Proxy.newProxyInstance(loader,new Class<?>[]{transport},api);
   Clock clock=new Clock(){public ZoneId getZone(){return ZoneOffset.UTC;}public Clock withZone(ZoneId zone){return this;}public Instant instant(){return remoteTime.get();}};
   Object http=construct(client,new Class<?>[]{transport},transportProxy),queue=construct(requests,new Class<?>[]{Clock.class,Duration.class},clock,Duration.ZERO);
   Object state=construct(runtime,new Class<?>[]{client,requests},http,queue);
   Object downloader=java.lang.reflect.Proxy.newProxyInstance(loader,new Class<?>[]{download},(proxy,method,args)->{downloads.incrementAndGet();Files.write((Path)args[2],TEXT);return null;});
   driver=(StorageProviderPlugin)construct(provider,new Class<?>[]{runtime,download},state,downloader);
  }catch(Exception e){throw new IllegalStateException(e);}
  var extensions=new ArrayList<>(providers.capture().values());extensions.removeIf(e->e.definition().type().equals("CLOUD115"));extensions.add(new StorageProviderRegistry.Extension(original.pluginId(),original.version(),driver,driver.definition()));providers.replaceAll(extensions);
 }
 private StorageNode save(String name){var ticket=logins.start("CLOUD115","cookie",COOKIE.toCharArray(),null);return logins.save(ticket.id(),"CLOUD115",null,Map.of(),Map.of(),(config,updates)->storage.createNode(name,"CLOUD115",config,updates,false,false));}
 @ParameterizedTest(name="HTTP {0}, accelerated={1}: actual driver pauses and resumes the same tool job")
 @CsvSource({"401,false","401,true","429,false","429,true"})
 @DirtiesContext(methodMode=DirtiesContext.MethodMode.AFTER_METHOD)
 void hashImportGlobalHttpFailurePausesWithoutConsumingRowsAndRecovers(int status,boolean accelerated){
  var node=storage.createNode("秒传故障隔离-"+status+"-"+accelerated,"CLOUD115",Map.of("accountId","12345"),
          Map.of("cookie",new SecretFieldUpdate(SecretUpdateAction.REPLACE,COOKIE)),false,false);
  String line="115://"+NAME+"|"+TEXT.length+"|"+sha()+"|"+sha();
  UUID id=UUID.randomUUID();importHttpStatus.set(status);
  tools.start("sha1-import",new com.unifiedmedia.cms.tools.PluginToolService.Start(id,node.getId(),"/",line+"\n"+line,"隔离目录",accelerated));
  await().atMost(Duration.ofSeconds(5)).untilAsserted(()->{
   var job=tools.get(id,0,100);
   assertThat(job).containsEntry("state","PAUSED").containsEntry("processed",0).containsEntry("total",2);
   assertThat(job.get("message")).asString().contains(status==401?"登录已失效":"请求受限");
  });
  assertThat(tools.remaining(id)).isEqualTo(line+"\n"+line+"\n");
  assertThat(remoteRequests.get()).isEqualTo(1);
  // An unchanged failed session or an active cooldown cannot issue more remote calls.
  await().atMost(Duration.ofSeconds(5)).untilAsserted(()->assertThat(tools.resume(id).get("state")).isIn("QUEUED","RUNNING"));
  await().atMost(Duration.ofSeconds(5)).untilAsserted(()->assertThat(tools.get(id,0,100)).containsEntry("state","PAUSED").containsEntry("processed",0));
  assertThat(remoteRequests.get()).isEqualTo(1);
  importHttpStatus.set(0);
  if(status==401){
   // A normal same-account re-login replaces only this test node's fictitious session.
   var ticket=logins.start("CLOUD115","cookie",COOKIE.replace("SEID=fixture","SEID=renewed").toCharArray(),node.getId());
   logins.save(ticket.id(),"CLOUD115",node.getId(),Map.of(),Map.of(),
           (config,updates)->storage.updateNode(node.getId(),node.getName(),"CLOUD115",config,updates,false,node.getAutoSwitchThreshold()));
  }else remoteTime.updateAndGet(now->now.plusSeconds(121));
  await().atMost(Duration.ofSeconds(5)).untilAsserted(()->assertThat(tools.resume(id).get("state")).isIn("QUEUED","RUNNING"));
  await().atMost(Duration.ofSeconds(5)).untilAsserted(()->{
   var job=tools.get(id,0,100);
   assertThat(job).containsEntry("state","COMPLETED").containsEntry("processed",2).containsEntry("batchAcceleration",accelerated);
   assertThat(job.get("counts")).isEqualTo(Map.of("EXISTS",2L));
  });
  assertThat(tools.remaining(id)).isEmpty();
  assertThat(downloads.get()).isZero();
  assertThat(Files.exists(ROOT.resolve("tools").resolve(id+".json"))).isTrue();
 }
 @Test void createApiPersistsCustomThresholdAndNegativeValueCannotCreateNode()throws Exception{
  var client=java.net.http.HttpClient.newHttpClient();String endpoint="http://127.0.0.1:"+port+"/api/storage-nodes";
  var body=new LinkedHashMap<String,Object>(Map.of("name","threshold-fixture","providerType","LOCAL","connectionConfig",Map.of(),"credentialUpdates",Map.of(),"isReadonly",false,"autoSwitchThreshold",37L*1024*1024*1024));
  var json=new com.fasterxml.jackson.databind.ObjectMapper();
  var response=client.send(java.net.http.HttpRequest.newBuilder(java.net.URI.create(endpoint)).header("Content-Type","application/json").POST(java.net.http.HttpRequest.BodyPublishers.ofString(json.writeValueAsString(body))).build(),java.net.http.HttpResponse.BodyHandlers.ofString());
  assertThat(response.statusCode()).isEqualTo(200);assertThat(json.readTree(response.body()).path("autoSwitchThreshold").asLong()).isEqualTo(37L*1024*1024*1024);
  long count=nodes.count(),secrets=jdbc.queryForObject("SELECT count(*) FROM managed_secrets",Long.class);body.put("autoSwitchThreshold",-1);
  var invalid=client.send(java.net.http.HttpRequest.newBuilder(java.net.URI.create(endpoint)).header("Content-Type","application/json").POST(java.net.http.HttpRequest.BodyPublishers.ofString(json.writeValueAsString(body))).build(),java.net.http.HttpResponse.BodyHandlers.ofString());
  assertThat(invalid.statusCode()).isEqualTo(400);assertThat(nodes.count()).isEqualTo(count);assertThat(jdbc.queryForObject("SELECT count(*) FROM managed_secrets",Long.class)).isEqualTo(secrets);
 }
 @Test void ticketStoresEncryptedCookieAndReadsThroughRealFileCache()throws Exception{
  var node=save("115协议连接");var visible=storage.getNodeResponse(node.getId());assertThat(visible.getIsReadonly()).isFalse();assertThat(visible.getConnectionConfig()).containsOnlyKeys("accountId");assertThat(visible.getCredentialStates()).containsEntry("cookie",true);assertThat(node.getConnectionConfig()).contains("managed:").doesNotContain("SEID");
  var file=storage.browseNode(node.getId(),"/").get(0);var adapter=adapters.getAdapter("CLOUD115");Path first=adapter.downloadToSandbox(node,file,"read-1"),second=adapter.downloadToSandbox(node,file,"read-2");assertThat(Files.readAllBytes(first)).isEqualTo(TEXT);assertThat(Files.readAllBytes(second)).isEqualTo(TEXT);assertThat(downloads.get()).isEqualTo(1);temporary.releaseFile(first);temporary.releaseFile(second);
  int before=reads.get();storage.browseNode(node.getId(),"/");assertThat(reads.get()).isEqualTo(before);storage.browseNode(node.getId(),"/",true);assertThat(reads.get()).isEqualTo(before+1);
 }
 @Test void lowercaseProxyUriDownloadsAndReusesContentCache()throws Exception{
  var node=save("115文件代理");
  String uri="cloud115://"+node.getId()+"//"+fileId;
  var request=java.net.http.HttpRequest.newBuilder(java.net.URI.create("http://127.0.0.1:"+port+"/api/vfs/proxy?uri="+java.net.URLEncoder.encode(uri,StandardCharsets.UTF_8))).GET().build();
  var client=java.net.http.HttpClient.newHttpClient();
  for(int i=0;i<2;i++){
   var response=client.send(request,java.net.http.HttpResponse.BodyHandlers.ofByteArray());
   assertThat(response.statusCode()).isEqualTo(200);
   assertThat(response.body()).isEqualTo(TEXT);
  }
  assertThat(downloads.get()).isEqualTo(1);
 }
 @Test void referencedAccountCannotBeReboundAndFailedSaveLeavesNoSecret(){
  var node=save("115账号保护");routings.saveAndFlush(StorageRouting.builder().mediaCategory("BOOK").attachmentRole("MAIN").primaryNode(node).pathTemplate("book.epub").outputDirectory("/").priority(0).build());
  long count=jdbc.queryForObject("SELECT count(*) FROM managed_secrets",Long.class);var before=node.getConfig();
  assertThatThrownBy(()->storage.updateNode(node.getId(),"wrong","CLOUD115",Map.of("accountId","999"),Map.of("cookie",new SecretFieldUpdate(SecretUpdateAction.REPLACE,"fake")),true,0L)).isInstanceOf(org.springframework.web.server.ResponseStatusException.class);
  assertThat(nodes.findById(node.getId()).orElseThrow().getConfig()).isEqualTo(before);assertThat(jdbc.queryForObject("SELECT count(*) FROM managed_secrets",Long.class)).isEqualTo(count);
 }
 @Test @org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable(named="CMS_115_BROWSER",matches="1")
 void realBrowserCookieLoginBrowsingAndOrganizer()throws Exception{
  var selected=new LinkedHashMap<String,Boolean>();selected.put("analysis.ai",false);
  productCatalog.sources().forEach(source->selected.put(source.capabilityId(),false));
  products.saveOrganizerSettings(Map.of("capabilities",selected,"retries",0,"exhausted","continue","internetSupplement",Map.of("enabled",false,"requiredFields",List.of("summary","tags","categories"))));
  var frontend=Path.of(System.getProperty("user.dir")).getParent().resolve("frontend");var command=new ProcessBuilder("node","node_modules/@playwright/test/cli.js","test","--config=playwright.cloud115-real.config.ts").directory(frontend.toFile()).redirectErrorStream(true).redirectOutput(Path.of("/tmp/cms-115-real-browser.log").toFile());
  command.environment().put("GRAPH01C_BACKEND","http://127.0.0.1:"+port);command.environment().put("GRAPH01C_WS","ws://127.0.0.1:"+port);var process=command.start();try{assertThat(process.waitFor(120,java.util.concurrent.TimeUnit.SECONDS)).isTrue();assertThat(process.exitValue()).isZero();}finally{if(process.isAlive()){process.descendants().forEach(ProcessHandle::destroyForcibly);process.destroyForcibly();}}
  assertThat(downloads.get()).isEqualTo(1);assertThat(jdbc.queryForObject("SELECT count(*) FROM pipeline_tasks WHERE status='SUCCESS'",Integer.class)).isGreaterThanOrEqualTo(1);
 }
}
