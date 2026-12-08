package com.unifiedmedia.cms.storage;
import com.unifiedmedia.cms.entity.*;
import com.unifiedmedia.cms.repository.*;
import com.unifiedmedia.cms.pipeline.storage.*;
import com.unifiedmedia.cms.pipeline.core.*;
import com.unifiedmedia.cms.pipeline.spi.*;
import com.unifiedmedia.cms.security.resolve.*;
import com.unifiedmedia.cms.service.StorageService;
import org.junit.jupiter.api.*;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.context.*;
import org.springframework.test.context.support.AbstractTestExecutionListener;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.boot.test.web.server.LocalServerPort;
import java.sql.*;
import java.nio.file.*;
import java.util.*;
import static org.assertj.core.api.Assertions.*;

@SpringBootTest(webEnvironment=SpringBootTest.WebEnvironment.RANDOM_PORT)
@DirtiesContext(classMode=DirtiesContext.ClassMode.AFTER_CLASS)
@TestExecutionListeners(listeners=StoragePluginIntegrationTest.Cleanup.class,mergeMode=TestExecutionListeners.MergeMode.MERGE_WITH_DEFAULTS)
class StoragePluginIntegrationTest {
 static final String ADMIN=System.getenv().getOrDefault("IT_ADMIN_URL","jdbc:postgresql://localhost:5432/postgres"),USER=System.getenv().getOrDefault("IT_ADMIN_USERNAME",System.getProperty("user.name")),PASSWORD=System.getenv().getOrDefault("IT_ADMIN_PASSWORD","");
 static final String DB="storage_plugin_it_"+UUID.randomUUID().toString().replace("-","").substring(0,10);
 static final Path ROOT,PLUGINS;
 static{try{ROOT=Files.createTempDirectory("cms-storage-plugin-it-");PLUGINS=com.unifiedmedia.cms.plugin.PluginTestCatalog.stageBuiltPlugins(ROOT.resolve("plugins"));StoragePluginFixture.stage(PLUGINS,"fixture-storage","FIXTURE_DISK");try(var c=DriverManager.getConnection(ADMIN,USER,PASSWORD);var s=c.createStatement()){s.execute("CREATE DATABASE "+DB);}Runtime.getRuntime().addShutdownHook(new Thread(StoragePluginIntegrationTest::drop));}catch(Exception e){throw new ExceptionInInitializerError(e);}}
 @DynamicPropertySource static void properties(DynamicPropertyRegistry r){
  r.add("cms.plugin.dir",()->PLUGINS.toString());r.add("spring.datasource.url",()->ADMIN.substring(0,ADMIN.lastIndexOf('/')+1)+DB);r.add("spring.datasource.username",()->USER);r.add("spring.datasource.password",()->PASSWORD);
  r.add("server.address",()->"127.0.0.1");r.add("cms.security.secrets.master-key",()->Base64.getEncoder().encodeToString(new byte[32]));r.add("cms.content.root",()->ROOT.resolve("managed").toString());r.add("cms.resources.temporary-root",()->ROOT.resolve("temporary").toString());r.add("cms.organizer.automation-enabled",()->"false");r.add("cms.maintenance.enabled",()->"false");r.add("cms.conversions.refresh.enabled",()->"false");r.add("cms.covers.refresh.enabled",()->"false");
 }
 static void drop(){try(var c=DriverManager.getConnection(ADMIN,USER,PASSWORD);var s=c.createStatement()){s.execute("DROP DATABASE IF EXISTS "+DB+" WITH (FORCE)");}catch(Exception ignored){}}
 public static class Cleanup extends AbstractTestExecutionListener{public int getOrder(){return 2500;}public void afterTestClass(TestContext context)throws Exception{drop();try(var paths=Files.walk(ROOT)){for(Path p:paths.sorted(Comparator.reverseOrder()).toList())Files.deleteIfExists(p);}}}
 @Autowired StorageRoutingRepository routings;
 @Autowired StorageService storage;@Autowired StorageProviderRegistry providers;@Autowired StorageAdapterRegistry adapters;@Autowired StorageNodeRepository nodes;@Autowired JdbcTemplate jdbc;@Autowired TemporaryFileService temporary;
 @Autowired com.unifiedmedia.cms.content.ResourceLocationSettingsService locations;
 @Autowired com.unifiedmedia.cms.product.ProductService products;
 @LocalServerPort int port;
 private StorageNode create(Path root){return storage.createNode("独立存储","FIXTURE_DISK",Map.of("root",root.toString()),Map.of("apiToken",new SecretFieldUpdate(SecretUpdateAction.REPLACE,"test-storage-token")),false,false);}
 @Test void independentProviderPersistsManagedCredentialReadsAndKeepsUnavailableConnections()throws Exception{
  Path root=Files.createTempDirectory(ROOT,"input-");Files.writeString(root.resolve("book.txt"),"第一章\n测试正文");var node=create(root);var publicNode=storage.getNodeResponse(node.getId());
  assertThat(publicNode.getProviderAvailable()).isTrue();assertThat(publicNode.getCredentialStates()).containsEntry("apiToken",true);assertThat(publicNode.getConnectionConfig()).containsOnlyKeys("root");assertThat(node.getConnectionConfig()).contains("managed:").doesNotContain("test-storage-token");
  assertThat(storage.testConnection(node.getId()).success()).isTrue();var file=storage.browseNode(node.getId(),"/").get(0);assertThat(file.getRemotePath()).isEqualTo("/book.txt");Path copy=adapters.getAdapter("FIXTURE_DISK").downloadToSandbox(node,file,"contract");assertThat(Files.readString(copy)).contains("测试正文");temporary.releaseFile(copy);
  var snapshot=providers.capture();var persisted=node.getConfig();providers.replaceAll(List.of());
  try{assertThat(storage.getAllNodeResponses()).anySatisfy(row->{assertThat(row.getId()).isEqualTo(node.getId());assertThat(row.getProviderAvailable()).isFalse();assertThat(row.getConnectionConfig()).isEmpty();});assertThat(nodes.findById(node.getId()).orElseThrow().getConfig()).isEqualTo(persisted);assertThatThrownBy(()->storage.browseNode(node.getId(),"/")).isInstanceOf(UnsupportedOperationException.class);}finally{providers.replaceAll(snapshot.values());}
  assertThat(storage.testConnection(node.getId()).success()).isTrue();
 }
 @Test void declarationProtectsNewSecretFieldsAndReferencedConnectionIdentity()throws Exception{
  Path root=Files.createTempDirectory(ROOT,"identity-");var node=create(root);long secrets=jdbc.queryForObject("SELECT count(*) FROM managed_secrets",Long.class);
  assertThatThrownBy(()->storage.createNode("invalid","FIXTURE_DISK",Map.of("root",root.toString(),"apiToken","test-storage-token"),Map.of(),false,false)).isInstanceOf(IllegalArgumentException.class);assertThat(jdbc.queryForObject("SELECT count(*) FROM managed_secrets",Long.class)).isEqualTo(secrets);
  routings.saveAndFlush(StorageRouting.builder().mediaCategory("BOOK").attachmentRole("MAIN").primaryNode(node).pathTemplate("book.epub").outputDirectory("/").priority(0).build());
  assertThatThrownBy(()->storage.updateNode(node.getId(),"renamed","FIXTURE_DISK",Map.of("root",root.resolve("other").toString()),Map.of("apiToken",SecretFieldUpdate.keep()),false,0L)).isInstanceOf(org.springframework.web.server.ResponseStatusException.class);
  var updated=storage.updateNode(node.getId(),"renamed","FIXTURE_DISK",Map.of("root",root.toString()),Map.of("apiToken",SecretFieldUpdate.keep()),false,0L);assertThat(updated.getName()).isEqualTo("renamed");assertThat(storage.getNodeResponse(node.getId()).getCredentialStates()).containsEntry("apiToken",true);
 }
 @Test @org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable(named="CMS_STORAGE_PLUGIN_BROWSER",matches="1")
 void realBrowserCreatesPluginConnectionAndOrganizesItsFile()throws Exception{
  Path input=Files.createTempDirectory(ROOT,"browser-");Files.writeString(input.resolve("《插件入库》插件作者.txt"),"书名：插件入库\n作者：插件作者\n第一章\n独立存储插件读取正文，进入现有整理流程。\n");
  products.saveOrganizerSettings(Map.of("capabilities",Map.of("analysis.ai",false,"metadata.jjwxc",false,"metadata.douban",false),"retries",0,"exhausted","continue","internetSupplement",Map.of("enabled",false,"requiredFields",List.of("summary","tags","categories"))));
  Files.createDirectory(input.resolve("published"));var destination=create(input);
  locations.save(new com.unifiedmedia.cms.content.ResourceLocationSettingsService.Update(false,destination.getId(),"/published"));
  Path frontend=Path.of(System.getProperty("user.dir")).getParent().resolve("frontend");var command=new ProcessBuilder("node","node_modules/@playwright/test/cli.js","test","--config=playwright.storage-plugin-real.config.ts").directory(frontend.toFile()).redirectErrorStream(true).redirectOutput(Path.of("/tmp/cms-storage-plugin-real-browser.log").toFile());
  command.environment().put("GRAPH01C_BACKEND","http://127.0.0.1:"+port);command.environment().put("GRAPH01C_WS","ws://127.0.0.1:"+port);command.environment().put("CMS_STORAGE_PLUGIN_ROOT",input.toString());var process=command.start();try{assertThat(process.waitFor(120,java.util.concurrent.TimeUnit.SECONDS)).isTrue();assertThat(process.exitValue()).isZero();}finally{if(process.isAlive()){process.descendants().forEach(ProcessHandle::destroyForcibly);process.destroyForcibly();}}
  assertThat(Files.readString(input.resolve("《插件入库》插件作者.txt"))).contains("独立存储插件读取正文");
  try(var artifacts=Files.walk(input.resolve("published"))){assertThat(artifacts.anyMatch(Files::isRegularFile)).isTrue();}
 }
}
