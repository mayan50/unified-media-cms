package com.unifiedmedia.cms.plugin;
import com.unifiedmedia.cms.storage.StoragePluginFixture;
import com.unifiedmedia.cms.pipeline.storage.*;
import com.unifiedmedia.cms.plugin.*;
import com.unifiedmedia.cms.pipeline.core.*;
import com.unifiedmedia.cms.pipeline.spi.*;
import com.unifiedmedia.cms.storage.spi.*;
import com.unifiedmedia.cms.entity.StorageNode;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;
import java.nio.file.*;
import java.util.*;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

class StorageProviderPluginTest {
 @TempDir Path root;
 @Test void independentlyPackagedProviderRegistersCallsAndBecomesUnavailableAfterReload()throws Exception{
  Path plugins=Files.createDirectory(root.resolve("plugins"));Path jar=StoragePluginFixture.stage(plugins,"fixture-storage","FIXTURE_DISK");
  var catalog=new StorageProviderRegistry();var manager=new Pf4jPluginManager(plugins);manager.setStorageProviders(catalog);
  try{
   manager.loadAllPlugins();assertThat(catalog.require("FIXTURE_DISK").identityFields()).containsExactly("root");
   assertThat(manager.captureBookPluginCatalog()).anySatisfy(e->assertThat(e.capabilities()).anySatisfy(c->assertThat(c.category()).isEqualTo("storage")));
   var temporary=mock(TemporaryFileService.class);when(temporary.createStagingFile()).thenAnswer(x->Files.createTempFile(root,"borrowed-",".tmp"));
   PipelineSecretResolver secrets=value->Optional.of(new PipelineResolvedSecret(){boolean closed;public byte[] copyBytes(){return "test-storage-token".getBytes();}public boolean isClosed(){return closed;}public void close(){closed=true;}});
   var runtime=new PluginRuntimeGate();var adapters=new StorageAdapterRegistry(List.of(),catalog,secrets,temporary,mock(FileContentCache.class),runtime);
   Path source=Files.createDirectory(root.resolve("source"));Files.writeString(source.resolve("a.txt"),"fixture content");
   var node=StorageNode.builder().id(UUID.randomUUID()).name("fixture").providerType("FIXTURE_DISK").connectionConfig("{\"root\":\""+source+"\",\"apiToken\":{}}").isReadonly(false).isMaintaining(false).build();
   var adapter=adapters.getAdapter("FIXTURE_DISK");var files=adapter.listFiles(node,"/");assertThat(files).hasSize(1);Path read=adapter.downloadToSandbox(node,files.get(0),"test");assertThat(Files.readString(read)).isEqualTo("fixture content");
   node.setIsReadonly(true);assertThatThrownBy(()->adapter.uploadFromSandbox(node,read,"/copy.txt")).hasMessageContaining("只读");assertThat(source.resolve("copy.txt")).doesNotExist();
   node.setIsReadonly(false);adapter.uploadFromSandbox(node,read,"/copy.txt");assertThat(Files.readString(source.resolve("copy.txt"))).isEqualTo("fixture content");
   assertThatThrownBy(()->adapter.rename(node,"/a.txt","b.txt")).isInstanceOf(UnsupportedOperationException.class);assertThat(adapter.supportsDirectoryWatch()).isFalse();
   try(var lease=runtime.borrow()){assertThatThrownBy(()->runtime.reload(()->0)).isInstanceOf(PluginOperationException.class);}
   Files.delete(jar);manager.reloadAllPlugins();assertThat(catalog.capture()).isEmpty();assertThatThrownBy(()->adapter.listFiles(node,"/")).hasMessageContaining("已变化");assertThatThrownBy(()->adapters.getAdapter("FIXTURE_DISK")).isInstanceOf(UnsupportedOperationException.class);
  }finally{manager.stopPlugins();manager.unloadPlugins();manager.cleanupSnapshots();}
 }
 @Test void duplicateOrBuiltinShadowingCannotReplacePublishedCatalog()throws Exception{
  Path plugins=Files.createDirectory(root.resolve("plugins"));StoragePluginFixture.stage(plugins,"first-storage","FIXTURE_DISK");
  var catalog=new StorageProviderRegistry();var manager=new Pf4jPluginManager(plugins);manager.setStorageProviders(catalog);
  try{
   manager.loadAllPlugins();var current=catalog.capture();StoragePluginFixture.stage(plugins,"second-storage","FIXTURE_DISK");
   assertThatThrownBy(manager::reloadAllPlugins).isInstanceOf(PluginOperationException.class).hasMessageContaining("预加载");
   assertThat(catalog.capture()).isSameAs(current);assertThat(manager.getPlugins()).hasSize(1);
  }finally{manager.stopPlugins();manager.unloadPlugins();manager.cleanupSnapshots();}
 }
 @Test void providerDefinitionRejectsSecretsInIdentityAndUnsupportedFields(){
  var spec=new PluginConfigurationSpec(List.of(ConfigFieldDef.secret("token","Token")),Set.of("token"));
  assertThatThrownBy(()->new StorageProviderDefinition("DRIVER","Driver","mdi-cloud-outline",spec,Set.of("token"),Set.of(StorageProviderDefinition.Capability.LIST,StorageProviderDefinition.Capability.READ))).hasMessageContaining("普通字段");
  var plugin=mock(StorageProviderPlugin.class);var definition=BuiltinStorageProviders.definitions().get("LOCAL");
  assertThatThrownBy(()->StorageProviderRegistry.validated(List.of(new StorageProviderRegistry.Extension("bad","1",plugin,definition)))).hasMessageContaining("冲突");
 }
 @Test void hostRejectsForeignAddressesAndRedactsUnstructuredDriverFailures(){
  var definition=new StorageProviderDefinition("EXTERNAL","External","mdi-cloud-outline",new PluginConfigurationSpec(List.of(ConfigFieldDef.text("root","Root","")),Set.of("root")),Set.of("root"),Set.of(StorageProviderDefinition.Capability.LIST,StorageProviderDefinition.Capability.READ));
  var driver=mock(StorageAdapter.class);when(driver.supports()).thenReturn("EXTERNAL");var plugin=mock(StorageProviderPlugin.class);when(plugin.createAdapter(any())).thenReturn(driver);
  var registry=new StorageProviderRegistry();registry.replaceAll(List.of(new StorageProviderRegistry.Extension("external-storage","1",plugin,definition)));
  var adapters=new StorageAdapterRegistry(List.of(),registry,mock(PipelineSecretResolver.class),mock(TemporaryFileService.class),mock(FileContentCache.class),new PluginRuntimeGate());
  var node=StorageNode.builder().id(UUID.randomUUID()).providerType("EXTERNAL").isReadonly(true).isMaintaining(false).build();
  when(driver.listFiles(node,"/",-1L)).thenReturn(com.unifiedmedia.cms.pipeline.core.ListingSample.complete(List.of(VfsFile.builder().storageNodeId(UUID.randomUUID()).providerType("EXTERNAL").fileName("a.txt").remotePath("/a.txt").build())));
  assertThatThrownBy(()->adapters.getAdapter("EXTERNAL").listFiles(node,"/")).isInstanceOf(com.unifiedmedia.cms.storage.spi.StorageProviderException.class).hasMessage("INVALID_RESPONSE");
  var source=VfsFile.builder().storageNodeId(node.getId()).providerType("EXTERNAL").fileName("a.txt").remotePath("/a.txt").contentHash("unverified").build();
  when(driver.listFiles(node,"/",-1L)).thenReturn(com.unifiedmedia.cms.pipeline.core.ListingSample.complete(List.of(source)));var snapshot=adapters.getAdapter("EXTERNAL").listFiles(node,"/");source.setRemotePath("https://invalid.example/private");
  assertThat(snapshot.get(0).getRemotePath()).isEqualTo("/a.txt");assertThat(snapshot.get(0).getContentHash()).isNull();
  when(driver.listFiles(node,"/",-1L)).thenThrow(new IllegalStateException("test-storage-token Authorization: private"));
  assertThatThrownBy(()->adapters.getAdapter("EXTERNAL").listFiles(node,"/")).isInstanceOf(com.unifiedmedia.cms.storage.spi.StorageProviderException.class).hasMessage("UNAVAILABLE").hasNoCause();
 }

 @Test void replacementCannotExposeStoredSecretReferencesOrChangeConnectionIdentity(){
  var old=new StorageProviderDefinition("EXTERNAL","External","mdi-cloud-outline",new PluginConfigurationSpec(List.of(ConfigFieldDef.text("root","Root",""),ConfigFieldDef.secret("token","Token")),Set.of("root","token")),Set.of("root"),Set.of(StorageProviderDefinition.Capability.LIST,StorageProviderDefinition.Capability.READ));
  var changed=new StorageProviderDefinition("EXTERNAL","External","mdi-cloud-outline",new PluginConfigurationSpec(List.of(ConfigFieldDef.text("root","Root",""),ConfigFieldDef.text("token","Token","")),Set.of("root")),Set.of("root"),old.capabilities());
  var plugin=mock(StorageProviderPlugin.class);var registry=new StorageProviderRegistry();var original=new StorageProviderRegistry.Extension("external-storage","1",plugin,old);registry.replaceAll(List.of(original));
  var replacement=new StorageProviderRegistry.Extension("external-storage","2",plugin,changed);
  assertThatThrownBy(()->registry.replaceAll(List.of(replacement))).hasMessageContaining("迁移");assertThat(registry.capture().get("EXTERNAL")).isSameAs(original);
  // A restart or reinstall has no previous in-memory declaration: persisted secretRefs still cannot become ordinary output.
  var restarted=new StorageProviderRegistry();restarted.replaceAll(List.of(replacement));var policy=new com.unifiedmedia.cms.security.storage.StorageCredentialPolicy(restarted);
  assertThat(policy.publicConfig("EXTERNAL",Map.of("root","/remote","token",Map.of("$secretRef","managed:"+UUID.randomUUID())))).containsOnlyKeys("root");
 }

}
