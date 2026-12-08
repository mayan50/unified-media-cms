package com.unifiedmedia.cms.pipeline.storage;

import com.unifiedmedia.cms.entity.StorageNode;
import com.unifiedmedia.cms.pipeline.core.*;
import com.unifiedmedia.cms.pipeline.spi.*;
import com.unifiedmedia.cms.repository.StorageNodeRepository;
import com.unifiedmedia.cms.security.store.ManagedSecretStore;
import com.unifiedmedia.cms.storage.spi.*;
import org.junit.jupiter.api.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;
import static org.mockito.Mockito.*;
import static com.unifiedmedia.cms.storage.spi.StorageProviderDefinition.Capability.*;

class StorageSessionRenewalTest {
    final StorageNodeRepository nodes=mock(StorageNodeRepository.class);
    final StorageProviderRegistry providers=new StorageProviderRegistry();
    final ManagedSecretStore secrets=mock(ManagedSecretStore.class);
    final StorageSessionRenewal renewal=new StorageSessionRenewal(nodes,providers,secrets);
    final UUID secretId=UUID.randomUUID();
    StorageNode current,snapshot;
    @BeforeEach void setup(){
        var schema=new PluginConfigurationSpec(List.of(ConfigFieldDef.text("accountId","账号",""),ConfigFieldDef.secret("cookie","Cookie")),Set.of("accountId","cookie"));
        var definition=new StorageProviderDefinition("QUARK","夸克","mdi-cloud",schema,Set.of("accountId"),Set.of(LIST,READ));
        providers.replaceAll(List.of(new StorageProviderRegistry.Extension("storage-quark","1",mock(StorageProviderPlugin.class),definition)));
        UUID id=UUID.randomUUID();String config="{\"accountId\":\"42\",\"cookie\":{\"$secretRef\":\"managed:"+secretId+"\"}}";
        current=StorageNode.builder().id(id).providerType("QUARK").isReadonly(true).isMaintaining(false).connectionConfig(config).build();
        snapshot=StorageNode.builder().id(id).providerType("QUARK").isReadonly(true).isMaintaining(false).connectionConfig(config).build();
        when(nodes.lockResourceConnection(id)).thenReturn(Optional.of(current));when(secrets.resolve(secretId)).thenAnswer(call->"old-session".getBytes(StandardCharsets.UTF_8));
    }
    @Test void sameAccountCanRenewReadonlyConnectionWithoutChangingItsReference(){
        var written=new ArrayList<String>();doAnswer(call->{written.add(new String(call.getArgument(1,byte[].class),StandardCharsets.UTF_8));return null;}).when(secrets).replace(eq(secretId),any());
        assertThat(renewal.replace("QUARK",snapshot,"cookie","old-session".toCharArray(),"new-session".toCharArray())).isTrue();
        assertThat(written).containsExactly("new-session");assertThat(current.getConfig()).isEqualTo(snapshot.getConfig());assertThat(current.getIsReadonly()).isTrue();
    }
    @Test void manualCookieReplacementCannotBeOverwritten(){assertThat(renewal.replace("QUARK",snapshot,"cookie","outdated-session".toCharArray(),"new-session".toCharArray())).isFalse();verify(secrets,never()).replace(any(),any());}
    @Test void changedAccountOrReferenceCannotBeRenewed(){current.setConnectionConfig(current.getConnectionConfig().replace("42","43"));assertThat(renewal.replace("QUARK",snapshot,"cookie","old-session".toCharArray(),"new-session".toCharArray())).isFalse();current.setConnectionConfig(snapshot.getConnectionConfig().replace(secretId.toString(),UUID.randomUUID().toString()));assertThat(renewal.replace("QUARK",snapshot,"cookie","old-session".toCharArray(),"new-session".toCharArray())).isFalse();verify(secrets,never()).replace(any(),any());}
    @Test void undeclaredFieldOrOtherProviderCannotWriteSecrets(){assertThatIllegalArgumentException().isThrownBy(()->renewal.replace("QUARK",snapshot,"accountId","42".toCharArray(),"43".toCharArray()));assertThatIllegalArgumentException().isThrownBy(()->renewal.replace("CLOUD115",snapshot,"cookie","old-session".toCharArray(),"new-session".toCharArray()));verifyNoInteractions(secrets);}
    @Test void maintenanceStopsRenewalAndLegacyServicesKeepThreeArgumentConstructor(){current.setIsMaintaining(true);assertThat(renewal.replace("QUARK",snapshot,"cookie","old-session".toCharArray(),"new-session".toCharArray())).isFalse();var services=new StoragePluginServices(value->Optional.empty(),mock(TemporaryFileService.class),mock(FileContentCache.class));assertThat(services.credentials().replaceIfCurrent(snapshot,"cookie",new char[]{'a'},new char[]{'b'})).isFalse();}
}
