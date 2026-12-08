package com.unifiedmedia.cms.plugins.quark;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.unifiedmedia.cms.UnifiedMediaCmsApplication;
import com.unifiedmedia.cms.entity.*;
import com.unifiedmedia.cms.repository.*;
import com.unifiedmedia.cms.pipeline.core.*;
import com.unifiedmedia.cms.pipeline.executor.*;
import com.unifiedmedia.cms.pipeline.executor.handlers.AssetFileDbHandler;
import com.unifiedmedia.cms.pipeline.spi.TemporaryFileService;
import com.unifiedmedia.cms.pipeline.storage.StorageAdapterRegistry;
import com.unifiedmedia.cms.product.SourceFileOperations;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.jdbc.core.JdbcTemplate;
import java.nio.file.*;
import java.sql.DriverManager;
import java.util.*;
import static org.assertj.core.api.Assertions.*;

/** Explicit opt-in. Copies encrypted credentials into an isolated DB and changes only its own new cloud folder. */
@EnabledIfEnvironmentVariable(named="CMS_QUARK_REAL_ACCOUNT",matches="1")
class QuarkRealAccountIntegrationTest {
 @TempDir Path root;
 @Test void realUploadPublicationRenameDeleteAndReadonly()throws Exception {
  var json=new ObjectMapper();
  var pointer=json.readTree(Path.of(System.getProperty("user.dir")).getParent().resolve("data/local-preview/quark-current.json").toFile());
  String admin=System.getenv().getOrDefault("IT_ADMIN_URL","jdbc:postgresql://localhost:5432/postgres"),user=System.getenv().getOrDefault("IT_ADMIN_USERNAME",System.getProperty("user.name")),password=System.getenv().getOrDefault("IT_ADMIN_PASSWORD","");
  String prefix=admin.substring(0,admin.lastIndexOf('/')+1),database="quark_real_it_"+UUID.randomUUID().toString().replace("-","").substring(0,10);
  UUID nodeId=UUID.fromString(System.getenv().getOrDefault("CMS_QUARK_REAL_NODE","abc08c91-08c8-49e4-b9e3-5cf709e8fe18"));
  String nodeJson,secretJson;
  try(var source=DriverManager.getConnection(prefix+pointer.path("database").asText(),user,password)){
   try(var query=source.prepareStatement("SELECT to_jsonb(n)::text FROM storage_nodes n WHERE id=? AND provider_type='QUARK'")){
    query.setObject(1,nodeId);try(var rows=query.executeQuery()){assertThat(rows.next()).isTrue();nodeJson=rows.getString(1);}
   }
   var config=json.readTree(json.readTree(nodeJson).path("connection_config").isTextual()?json.readTree(nodeJson).path("connection_config").asText():json.readTree(nodeJson).path("connection_config").toString());
   UUID secretId=UUID.fromString(config.path("cookie").path("$secretRef").asText().substring("managed:".length()));
   try(var query=source.prepareStatement("SELECT to_jsonb(s)::text FROM managed_secrets s WHERE id=?")){
    query.setObject(1,secretId);try(var rows=query.executeQuery()){assertThat(rows.next()).isTrue();secretJson=rows.getString(1);}
   }
  }
  var plugins=com.unifiedmedia.cms.plugin.PluginTestCatalog.stageBuiltPlugins(root.resolve("plugins"));
  try(var connection=DriverManager.getConnection(admin,user,password);var statement=connection.createStatement()){statement.execute("CREATE DATABASE "+database);}
  try(var context=new SpringApplicationBuilder(UnifiedMediaCmsApplication.class).run(
   "--spring.datasource.url="+prefix+database,"--spring.datasource.username="+user,"--spring.datasource.password="+password,
   "--server.address=127.0.0.1","--server.port=0","--spring.config.import=","--cms.plugin.dir="+plugins,
   "--cms.security.secrets.master-key=","--cms.security.secrets.key-file="+pointer.path("keyFile").asText(),
   "--cms.content.root="+root.resolve("content"),"--cms.resources.temporary-root="+root.resolve("resources"),
   "--cms.metadata-cache.redis-host=","--cms.organizer.automation-enabled=false","--cms.maintenance.enabled=false","--cms.conversions.refresh.enabled=false","--cms.covers.refresh.enabled=false")){
   var jdbc=context.getBean(JdbcTemplate.class);
   jdbc.update("INSERT INTO managed_secrets SELECT * FROM json_populate_record(NULL::managed_secrets,?::json)",secretJson);
   jdbc.update("INSERT INTO storage_nodes SELECT * FROM json_populate_record(NULL::storage_nodes,jsonb_set(?::jsonb,'{is_readonly}','false'::jsonb)::json)",nodeJson);
   var nodes=context.getBean(StorageNodeRepository.class);var node=nodes.findById(nodeId).orElseThrow();
   var adapter=context.getBean(StorageAdapterRegistry.class).getAdapter("QUARK");var temporary=context.getBean(TemporaryFileService.class);
   if("1".equals(System.getenv("CMS_QUARK_VERIFY_LARGE_DOWNLOAD"))){
    String existing="/20ef68521e784bf1a934fef80a81afeb/c08104def7204d6ba47702a0e5036b50/07e4969ecc0e42178208e0aff7c09b67/460577ded0a74c80835addececb88dc6";
    var input=VfsFile.builder().storageNodeId(nodeId).providerType("QUARK").remotePath(existing).build();
    for(int attempt=1;attempt<=2;attempt++){
     long started=System.nanoTime();Path downloaded=adapter.downloadToSandbox(node,input,"quark-large-download-"+attempt);
     try{
      assertThat(Files.size(downloaded)).isEqualTo(55032364);
      var digest=java.security.MessageDigest.getInstance("SHA-256");
      try(var stream=Files.newInputStream(downloaded)){byte[] chunk=new byte[65536];for(int count;(count=stream.read(chunk))>=0;)digest.update(chunk,0,count);}
      assertThat(HexFormat.of().formatHex(digest.digest())).isEqualTo("d9cf6e2c4fc02104f0e137b123a0efaa1239d2fad6a8b8be6f9efd02d6fe2a60");
      System.out.println("QUARK_REAL large read="+attempt+" bytes=55032364 sha256=verified seconds="+(System.nanoTime()-started)/1e9);
     }finally{temporary.releaseFile(downloaded);}
    }
    return;
   }
   String probeId=System.getenv("CMS_QUARK_READ_PROBE_FID");
   String listParent=System.getenv("CMS_QUARK_LIST_PROBE_PARENT");
   String downloadProbe=System.getenv("CMS_QUARK_DOWNLOAD_PROBE_FID");
   if(probeId!=null||listParent!=null||downloadProbe!=null){
    if(listParent!=null)assertThat(listParent).matches("[a-f0-9]{32}");
    if(probeId!=null)assertThat(probeId).matches("[a-zA-Z0-9_-]{1,100}");
    if(downloadProbe!=null)assertThat(downloadProbe).matches("[a-f0-9]{32}");
    var probeConfig=json.readValue(node.getConnectionConfig(),new com.fasterxml.jackson.core.type.TypeReference<Map<String,Object>>(){});
    try(var secret=context.getBean(com.unifiedmedia.cms.security.resolve.SecretConfigValueResolver.class).resolveSensitiveValue(probeConfig.get("cookie")).orElseThrow()){
     byte[] bytes=secret.copyBytes();
     try{
      String cookie=new String(bytes,java.nio.charset.StandardCharsets.UTF_8);
      var client=java.net.http.HttpClient.newBuilder().connectTimeout(java.time.Duration.ofSeconds(10)).build();
      var paths=downloadProbe!=null?List.of("/file/download?"):listParent==null?List.of("/file/info?fid="+probeId,"/file?fids="+probeId):List.of(
              "/file/sort?pdir_fid="+listParent+"&_page=1&_size=1000&_fetch_total=1&_sort=file_type:asc,file_name:asc",
              "/file/sort?pdir_fid="+listParent+"&_page=2&_size=1000&_fetch_total=1&_sort=file_type:asc,file_name:asc");
      var observedIds=new HashSet<String>();
      for(String path:paths){
       var requestBuilder=java.net.http.HttpRequest.newBuilder(java.net.URI.create("https://drive-pc.quark.cn/1/clouddrive"+path+"&pr=ucpro&fr=pc"))
        .header("Cookie",cookie).header("Referer","https://pan.quark.cn/").header("User-Agent","Mozilla/5.0").timeout(java.time.Duration.ofSeconds(30));
       var request=downloadProbe==null?requestBuilder.GET().build():requestBuilder.header("Content-Type","application/json").POST(java.net.http.HttpRequest.BodyPublishers.ofString(json.writeValueAsString(Map.of("fids",List.of(downloadProbe))))).build();
       var response=client.send(request,java.net.http.HttpResponse.BodyHandlers.ofString());
       var data=json.readTree(response.body());
       System.out.println("QUARK_READ_PROBE endpoint="+path+" http="+response.statusCode()+" status="+data.path("status")+" code="+data.path("code")+" data="+data.path("data").getNodeType());
       if(downloadProbe!=null){
        String message=data.path("message").asText();
        System.out.println("QUARK_DOWNLOAD_PROBE reasonHints="+Map.of("member",message.contains("会员")||message.toLowerCase(java.util.Locale.ROOT).contains("vip"),"restricted",message.contains("限制")||message.contains("违规"),"missing",message.contains("不存在")));
        continue;
       }
       var item=data.path("data");if(item.has("list"))item=item.path("list");
       if(listParent!=null){
        assertThat(response.statusCode()).isEqualTo(200);assertThat(item.isArray()).isTrue();assertThat(item.isEmpty()).isFalse();
        for(var entry:item)assertThat(observedIds.add(entry.path("fid").asText())).isTrue();
        System.out.println("QUARK_LIST_PROBE returned="+item.size()+" total="+data.path("metadata").path("_total")+" cumulativeDistinct="+observedIds.size());
       }
       if(item.isArray()&&!item.isEmpty())item=item.get(0);
       var safe=json.createObjectNode();for(String field:List.of("fid","file_name","pdir_fid","file_type","file","size","updated_at","l_updated_at","sha1","md5"))if(item.has(field))safe.set(field,item.get(field));
       System.out.println("QUARK_READ_PROBE fields="+safe);
       java.util.concurrent.TimeUnit.SECONDS.sleep(2);
      }
     }finally{Arrays.fill(bytes,(byte)0);}
    }
    return;
   }
   String cleanupOnly=System.getenv("CMS_QUARK_CLEANUP_FOLDER");
   if(cleanupOnly!=null){
    assertThat(cleanupOnly).matches("/__umc_acceptance_[0-9a-f]{32}");
    adapter.refreshDirectory(node,"/");
    if(adapter.exists(node,cleanupOnly))adapter.delete(node,adapter.canonicalPath(node,cleanupOnly));
    assertThat(adapter.exists(node,cleanupOnly)).isFalse();System.out.println("QUARK_REAL requested owned folder cleanup: PASS");return;
   }
   String folder="/__umc_acceptance_"+UUID.randomUUID().toString().replace("-","");
   System.out.println("QUARK_REAL owned test folder="+folder);
   long cleanupDelay=0;
   try{
    Path input=Files.writeString(root.resolve("sample.txt"),"第一章\nQUARK写入、回读与地址关联验证。\n");
    String uploaded=adapter.publishFromSandbox(node,input,folder+"/样例.txt");
    assertThat(uploaded).matches("/[a-zA-Z0-9_-]+/[a-zA-Z0-9_-]+");String parent=uploaded.substring(0,uploaded.lastIndexOf('/'));
    assertThat(adapter.listFiles(node,parent)).anySatisfy(f->{assertThat(f.getFileName()).isEqualTo("样例.txt");assertThat(f.getRemotePath()).isEqualTo(uploaded);});
    Path borrowed=adapter.downloadToSandbox(node,VfsFile.builder().storageNodeId(nodeId).providerType("QUARK").remotePath(uploaded).build(),"real-small");
    try{assertThat(Files.mismatch(input,borrowed)).isEqualTo(-1);}finally{temporary.releaseFile(borrowed);}
    var operations=context.getBean(SourceFileOperations.class);
    var rename=operations.preview(new SourceFileOperations.Request(nodeId,parent,List.of(uploaded),SourceFileOperations.Action.RENAME,"改名验证.txt"));
    assertThat(rename.items()).allSatisfy(item->assertThat(item.allowed()).isTrue());
    assertThat(operations.execute(rename.token()).items()).allSatisfy(item->assertThat(item.completed()).isTrue());
    assertThat(adapter.listFiles(node,parent)).anySatisfy(f->assertThat(f.getFileName()).isEqualTo("改名验证.txt"));
    node.setIsReadonly(true);nodes.saveAndFlush(node);
    assertThatThrownBy(()->adapter.publishFromSandbox(node,input,folder+"/禁止写入.txt")).isInstanceOf(RuntimeException.class);
    assertThatThrownBy(()->operations.preview(new SourceFileOperations.Request(nodeId,parent,List.of(uploaded),SourceFileOperations.Action.DELETE,null))).isInstanceOf(RuntimeException.class);
    node.setIsReadonly(false);nodes.saveAndFlush(node);
    var deletion=operations.preview(new SourceFileOperations.Request(nodeId,parent,List.of(uploaded),SourceFileOperations.Action.DELETE,null));
    assertThat(operations.execute(deletion.token()).items()).allSatisfy(item->assertThat(item.completed()).isTrue());
    assertThat(adapter.exists(node,uploaded)).isFalse();
    var work=context.getBean(AssetRepository.class).saveAndFlush(Asset.builder().title("QUARK发布验收").mediaType("BOOK").build());
    var command=VfsSaveCommand.fromSandbox(input.toFile(),MediaCategory.BOOK,AssetRole.CONVERTED_DOCUMENT,TargetEntityType.ASSET_FILE,"已发布.txt");
    var owner=new PublicationOwner(work.getId(),null,null,null,Set.of());
    var publication=context.getBean(VerifiedFilePublication.class);var writer=context.getBean(AssetFileDbHandler.class);
    var result=publication.publishFile(command,node,folder+"/已发布.txt",owner,writer::savePublication);
    UUID record=jdbc.queryForObject("SELECT id FROM asset_files WHERE asset_id=? AND remote_path=?",UUID.class,work.getId(),result.getRemotePath());
    assertThat(jdbc.queryForObject("SELECT file_name FROM asset_files WHERE id=?",String.class,record)).isEqualTo("已发布.txt");
    Files.writeString(input,"第一章\nQUARK替换后应更新同一条文件记录。\n");
    var replaced=publication.publishFile(command,node,folder+"/已发布.txt",owner,writer::savePublication);
    assertThat(jdbc.queryForObject("SELECT remote_path FROM asset_files WHERE id=?",String.class,record)).isEqualTo(replaced.getRemotePath());
    assertThat(jdbc.queryForObject("SELECT count(*) FROM asset_files WHERE asset_id=?",Integer.class,work.getId())).isEqualTo(1);
    var content=context.getBean(com.unifiedmedia.cms.content.BookContentStorage.class);
    var document=com.unifiedmedia.cms.pipeline.payload.BookDocument.of(MediaFormat.TXT,"受管正文.txt",java.nio.charset.StandardCharsets.UTF_8,"第一章\n受管正文写入夸克后，应完整回读。\n");
    var prepared=content.prepare(document);
    try{
     String address=content.upload(node,folder,folder+"/正文/"+prepared.suffix(),prepared,document);
     var descriptor=AssetFile.builder().storageNodeId(nodeId).remotePath(address).contentEncoding(prepared.encoding()).contentHash(prepared.storedHash()).fileSize(prepared.storedBytes()).logicalSize(prepared.logicalBytes()).build();
     assertThat(content.read(node,descriptor)).isEqualTo(document.content());
     System.out.println("QUARK_REAL managed compressed book content upload/read: PASS");
    }finally{content.release(prepared);}
    System.out.println("QUARK_REAL small upload/read, source rename/delete, readonly and publication replacement: PASS");

   }catch(com.unifiedmedia.cms.storage.spi.StorageProviderException failure){
    if(failure.code()==com.unifiedmedia.cms.storage.spi.StorageProviderException.Code.RATE_LIMITED)cleanupDelay=Math.max(60,failure.retryAfterSeconds());
    throw failure;
   }finally{
    if(cleanupDelay>0)java.util.concurrent.TimeUnit.SECONDS.sleep(cleanupDelay);
    adapter.refreshDirectory(node,"/");
    if(adapter.exists(node,folder)){adapter.delete(node,adapter.canonicalPath(node,folder));assertThat(adapter.exists(node,folder)).isFalse();}
    System.out.println("QUARK_REAL owned cloud folder cleanup: PASS");
   }
  }finally{try(var connection=DriverManager.getConnection(admin,user,password);var statement=connection.createStatement()){statement.execute("DROP DATABASE IF EXISTS "+database+" WITH (FORCE)");}}
 }
}
