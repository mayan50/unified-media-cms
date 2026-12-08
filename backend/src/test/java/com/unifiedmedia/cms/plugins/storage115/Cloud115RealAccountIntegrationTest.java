package com.unifiedmedia.cms.plugins.storage115;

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
@EnabledIfEnvironmentVariable(named="CMS_115_REAL_ACCOUNT",matches="1")
class Cloud115RealAccountIntegrationTest {
 @TempDir Path root;
 @Test void realUploadPublicationRenameDeleteReadonlyAndLargeDownload()throws Exception {
  var json=new ObjectMapper();
  var pointer=json.readTree(Path.of(System.getProperty("user.dir")).getParent().resolve("data/local-preview/current.json").toFile());
  String admin=System.getenv().getOrDefault("IT_ADMIN_URL","jdbc:postgresql://localhost:5432/postgres"),user=System.getenv().getOrDefault("IT_ADMIN_USERNAME",System.getProperty("user.name")),password=System.getenv().getOrDefault("IT_ADMIN_PASSWORD","");
  String prefix=admin.substring(0,admin.lastIndexOf('/')+1),database="cloud115_real_it_"+UUID.randomUUID().toString().replace("-","").substring(0,10);
  UUID nodeId=UUID.fromString(System.getenv().getOrDefault("CMS_115_REAL_NODE","e788520f-96ea-4f42-89bc-371b19b59e96"));
  String nodeJson,secretJson;
  try(var source=DriverManager.getConnection(prefix+pointer.path("database").asText(),user,password)){
   try(var query=source.prepareStatement("SELECT to_jsonb(n)::text FROM storage_nodes n WHERE id=? AND provider_type='CLOUD115'")){
    query.setObject(1,nodeId);try(var rows=query.executeQuery()){assertThat(rows.next()).isTrue();nodeJson=rows.getString(1);}
   }
   var config=json.readTree(json.readTree(nodeJson).path("connection_config").isTextual()?json.readTree(nodeJson).path("connection_config").asText():json.readTree(nodeJson).path("connection_config").toString());
   UUID secretId=UUID.fromString(config.path("cookie").path("$secretRef").asText().substring("managed:".length()));
   try(var query=source.prepareStatement("SELECT to_jsonb(s)::text FROM managed_secrets s WHERE id=?")){
    query.setObject(1,secretId);try(var rows=query.executeQuery()){assertThat(rows.next()).isTrue();secretJson=rows.getString(1);}
   }
  }
  var plugins=com.unifiedmedia.cms.plugin.PluginTestCatalog.stageBuiltPlugins(root.resolve("plugins"));
  if("1".equals(System.getenv("CMS_115_VERIFY_INSTALLED_DRIVER"))){
   Path installed=Path.of(pointer.path("release").asText()).resolve("plugins/storage-115-1.0.0.jar");
   Files.copy(installed,plugins.resolve("storage-115.jar"),StandardCopyOption.REPLACE_EXISTING);
   System.out.println("115_REAL using installed main driver sha256="+HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-256").digest(Files.readAllBytes(installed))));
  }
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
   var adapter=context.getBean(StorageAdapterRegistry.class).getAdapter("CLOUD115");var temporary=context.getBean(TemporaryFileService.class);
   if("1".equals(System.getenv("CMS_115_CAPACITY_ONLY"))){
    var first=adapter.getStorageMetrics(node);var second=adapter.getStorageMetrics(node,"/");
    assertThat(first.totalCapacity()).isPositive();assertThat(first.usedCapacity()).isBetween(0L,first.totalCapacity());
    assertThat(first.availableCapacity()).isEqualTo(first.totalCapacity()-first.usedCapacity());assertThat(second).isEqualTo(first);
    System.out.println("115_REAL_CAPACITY PASS total="+first.totalCapacity()+" used="+first.usedCapacity()+" available="+first.availableCapacity());
    var shown=context.getBean(com.unifiedmedia.cms.service.StorageService.class).getStorageNodeStats().stream().filter(row->nodeId.toString().equals(row.get("nodeId"))).findFirst().orElseThrow();
    assertThat(shown.get("metrics")).isInstanceOf(com.unifiedmedia.cms.service.StorageCapacityService.Capacity.class);
    assertThat(((com.unifiedmedia.cms.service.StorageCapacityService.Capacity)shown.get("metrics")).totalCapacity()).isEqualTo(first.totalCapacity());
    return;
   }
   String folder="/__umc_acceptance_"+UUID.randomUUID().toString().replace("-","");
   try{
    Path input=Files.writeString(root.resolve("sample.txt"),"第一章\n115写入、回读与地址关联验证。\n");
    String uploaded=adapter.publishFromSandbox(node,input,folder+"/样例.txt");
    assertThat(uploaded).matches("/[0-9]+/[0-9]+");String parent=uploaded.substring(0,uploaded.lastIndexOf('/'));
    assertThat(adapter.listFiles(node,parent)).anySatisfy(f->{assertThat(f.getFileName()).isEqualTo("样例.txt");assertThat(f.getRemotePath()).isEqualTo(uploaded);});
    Path borrowed=adapter.downloadToSandbox(node,VfsFile.builder().storageNodeId(nodeId).providerType("CLOUD115").remotePath(uploaded).build(),"real-small");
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
    var work=context.getBean(AssetRepository.class).saveAndFlush(Asset.builder().title("115发布验收").mediaType("BOOK").build());
    var command=VfsSaveCommand.fromSandbox(input.toFile(),MediaCategory.BOOK,AssetRole.CONVERTED_DOCUMENT,TargetEntityType.ASSET_FILE,"已发布.txt");
    var owner=new PublicationOwner(work.getId(),null,null,null,Set.of());
    var publication=context.getBean(VerifiedFilePublication.class);var writer=context.getBean(AssetFileDbHandler.class);
    var result=publication.publishFile(command,node,folder+"/已发布.txt",owner,writer::savePublication);
    UUID record=jdbc.queryForObject("SELECT id FROM asset_files WHERE asset_id=? AND remote_path=?",UUID.class,work.getId(),result.getRemotePath());
    assertThat(jdbc.queryForObject("SELECT file_name FROM asset_files WHERE id=?",String.class,record)).isEqualTo("已发布.txt");
    Files.writeString(input,"第一章\n115替换后应更新同一条文件记录。\n");
    var replaced=publication.publishFile(command,node,folder+"/已发布.txt",owner,writer::savePublication);
    assertThat(jdbc.queryForObject("SELECT remote_path FROM asset_files WHERE id=?",String.class,record)).isEqualTo(replaced.getRemotePath());
    assertThat(jdbc.queryForObject("SELECT count(*) FROM asset_files WHERE asset_id=?",Integer.class,work.getId())).isEqualTo(1);
    var content=context.getBean(com.unifiedmedia.cms.content.BookContentStorage.class);
    var document=com.unifiedmedia.cms.pipeline.payload.BookDocument.of(MediaFormat.TXT,"受管正文.txt",java.nio.charset.StandardCharsets.UTF_8,"第一章\n受管正文写入115后，应完整回读。\n");
    var prepared=content.prepare(document);
    try{
     String address=content.upload(node,folder,folder+"/正文/"+prepared.suffix(),prepared,document);
     var descriptor=AssetFile.builder().storageNodeId(nodeId).remotePath(address).contentEncoding(prepared.encoding()).contentHash(prepared.storedHash()).fileSize(prepared.storedBytes()).logicalSize(prepared.logicalBytes()).build();
     assertThat(content.read(node,descriptor)).isEqualTo(document.content());
     System.out.println("115_REAL managed compressed book content upload/read: PASS");
    }finally{content.release(prepared);}
    System.out.println("115_REAL small upload/read, source rename/delete, readonly and publication replacement: PASS");
    if("1".equals(System.getenv("CMS_115_REAL_LARGE"))){
     Path large=root.resolve("large.bin");try(var file=new java.io.RandomAccessFile(large.toFile(),"rw")){file.setLength(201L*1024*1024);}
     String actual=adapter.publishFromSandbox(node,large,folder+"/large.bin");
     Path downloaded=adapter.downloadToSandbox(node,VfsFile.builder().storageNodeId(nodeId).providerType("CLOUD115").remotePath(actual).build(),"real-large");
     try{assertThat(Files.size(downloaded)).isEqualTo(201L*1024*1024);assertThat(Files.mismatch(large,downloaded)).isEqualTo(-1);}finally{temporary.releaseFile(downloaded);}
     System.out.println("115_REAL 201MiB upload and full download byte comparison: PASS");
    }
   }finally{
    adapter.refreshDirectory(node,"/");
    if(adapter.exists(node,folder)){adapter.delete(node,adapter.canonicalPath(node,folder));assertThat(adapter.exists(node,folder)).isFalse();}
    System.out.println("115_REAL owned cloud folder cleanup: PASS");
   }
  }finally{try(var connection=DriverManager.getConnection(admin,user,password);var statement=connection.createStatement()){statement.execute("DROP DATABASE IF EXISTS "+database+" WITH (FORCE)");}}
 }
}
