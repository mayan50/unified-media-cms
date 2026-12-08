package com.unifiedmedia.cms.pipeline.storage;
import com.unifiedmedia.cms.entity.StorageNode;
import com.unifiedmedia.cms.pipeline.core.*;
import com.unifiedmedia.cms.pipeline.spi.PluginConfigurationSpec;
import com.unifiedmedia.cms.plugin.PluginRuntimeGate;
import com.unifiedmedia.cms.storage.spi.*;
import org.junit.jupiter.api.Test;
import java.util.*;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalStateException;
import static org.mockito.Mockito.*;
import static com.unifiedmedia.cms.storage.spi.StorageProviderDefinition.Capability.*;

class PluginStorageHashImportTest {
    @Test void registeredStorageAdapterForwardsVerificationEvidence() {
        var schema = new PluginConfigurationSpec(List.of(ConfigFieldDef.text("accountId","账号","")), Set.of("accountId"));
        var definition = new StorageProviderDefinition("FIXTURE","fixture","mdi-cloud",schema,Set.of("accountId"),Set.of(LIST,READ,WRITE));
        var plugin = mock(StorageProviderPlugin.class);
        var delegate = mock(StorageAdapter.class);
        when(delegate.supports()).thenReturn("FIXTURE");
        when(plugin.createAdapter(any())).thenReturn(delegate);
        var providers = new StorageProviderRegistry();
        providers.replaceAll(List.of(new StorageProviderRegistry.Extension("fixture-storage","1.0",plugin,definition)));
        var registry = new StorageAdapterRegistry(List.of(), providers, mock(com.unifiedmedia.cms.pipeline.spi.PipelineSecretResolver.class),
                mock(com.unifiedmedia.cms.pipeline.spi.TemporaryFileService.class), mock(com.unifiedmedia.cms.pipeline.spi.FileContentCache.class), new PluginRuntimeGate());
        var node = StorageNode.builder().id(UUID.randomUUID()).providerType("FIXTURE").build();
        var input = java.nio.file.Path.of("/tmp/fixture-input");
        when(delegate.verifyContent(node,"/123",input)).thenReturn(Optional.of(true));
        assertThat(registry.getAdapter("FIXTURE").verifyContent(node,"/123",input)).contains(true);
        verify(delegate).verifyContent(node,"/123",input);
    }

    @Test void boundHashCapabilityRespectsReadonlyMaintenanceAndReload(){
        var schema=new PluginConfigurationSpec(List.of(ConfigFieldDef.text("accountId","账号","")),Set.of("accountId"));
        var definition=new StorageProviderDefinition("FIXTURE","fixture","mdi-cloud",schema,Set.of("accountId"),Set.of(LIST,READ,WRITE,HASH_IMPORT));
        var owner=new StorageProviderRegistry.Extension("fixture-storage","1.0",mock(StorageProviderPlugin.class),definition);
        var registry=new StorageProviderRegistry();registry.replaceAll(List.of(owner));var delegate=mock(StorageAdapter.class);when(delegate.supports()).thenReturn("FIXTURE");when(delegate.supportsHashImport()).thenReturn(true);
        var adapter=new PluginStorageAdapter(registry,owner,delegate,new PluginRuntimeGate());
        var node=StorageNode.builder().id(UUID.randomUUID()).providerType("FIXTURE").isReadonly(true).isMaintaining(false).build();
        var request=new HashImport.Request("file.txt",1,"A".repeat(40),"A".repeat(40),List.of());
        assertThatIllegalStateException().isThrownBy(()->adapter.importByHash(node,"/",request));verify(delegate,never()).importByHash(any(),anyString(),any());
        node.setIsReadonly(false);node.setIsMaintaining(true);assertThatIllegalStateException().isThrownBy(()->adapter.importByHash(node,"/",request));
        node.setIsMaintaining(false);when(delegate.importByHash(node,"/",request)).thenReturn(new HashImport.Result(HashImport.Status.IMPORTED,"/123"));
        assertThat(adapter.importByHash(node,"/",request).path()).isEqualTo("/123");
        when(delegate.supportsHashImportBatch()).thenReturn(true);assertThat(adapter.supportsHashImportBatch()).isTrue();
        var batch=mock(HashImport.Batch.class);when(delegate.openHashImportBatch(node,"/")).thenReturn(batch);when(batch.importByHash(request)).thenReturn(new HashImport.Result(HashImport.Status.IMPORTED,"/123"));
        try(var guarded=adapter.openHashImportBatch(node,"/")){
            node.setIsReadonly(true);assertThatIllegalStateException().isThrownBy(()->guarded.importByHash(request));verify(batch,never()).importByHash(any());
            node.setIsReadonly(false);assertThat(guarded.importByHash(request).path()).isEqualTo("/123");guarded.verify();verify(batch).verify();
            node.setIsMaintaining(true);assertThatIllegalStateException().isThrownBy(guarded::verify);node.setIsMaintaining(false);
        }
        verify(batch).close();
        registry.replaceAll(List.of());assertThatIllegalStateException().isThrownBy(()->adapter.importByHash(node,"/",request));
    }
}
