package com.unifiedmedia.cms.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.unifiedmedia.cms.entity.StorageNode;
import com.unifiedmedia.cms.pipeline.core.ConfigFieldDef;
import com.unifiedmedia.cms.pipeline.core.StorageAdapter;
import com.unifiedmedia.cms.pipeline.spi.PluginConfigurationSpec;
import com.unifiedmedia.cms.pipeline.storage.StorageAdapterRegistry;
import com.unifiedmedia.cms.pipeline.storage.StorageProviderRegistry;
import com.unifiedmedia.cms.repository.*;
import com.unifiedmedia.cms.security.resolve.SecretConfigWriteService;
import com.unifiedmedia.cms.security.storage.StorageCredentialPolicy;
import com.unifiedmedia.cms.storage.spi.StorageProviderDefinition;
import com.unifiedmedia.cms.storage.spi.StorageProviderPlugin;
import com.unifiedmedia.cms.storage.spi.StorageRequestRateLimit;
import org.junit.jupiter.api.Test;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

import static com.unifiedmedia.cms.storage.spi.StorageProviderDefinition.Capability.*;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.*;

class StorageRateLimitSaveTest {
    @Test
    void publishesSavedSettingsOnlyAfterCommit() {
        String type = "TEST_RATE_LIMIT";
        var providers = new StorageProviderRegistry();
        var definition = new StorageProviderDefinition(type, "Test", "mdi-server",
                new PluginConfigurationSpec(List.of(ConfigFieldDef.text("endpointId", "Endpoint", "")),
                        Set.of("endpointId")), Set.of("endpointId"), Set.of(LIST, READ, WRITE, REQUEST_RATE_LIMIT));
        providers.replaceAll(List.of(new StorageProviderRegistry.Extension("test-rate-limit", "1",
                mock(StorageProviderPlugin.class), definition)));
        var nodes = mock(StorageNodeRepository.class);
        var adapters = mock(StorageAdapterRegistry.class);
        var adapter = mock(StorageAdapter.class);
        var service = new StorageService(nodes, mock(AssetFileRepository.class), mock(AssetAttachmentRepository.class),
                mock(TrashFileRepository.class), mock(StorageRoutingRepository.class), mock(SysOpsJobRepository.class),
                new ObjectMapper(), adapters, providers, mock(SecretConfigWriteService.class),
                new StorageCredentialPolicy(providers), mock(StorageCapacityDisplayCache.class));
        UUID id = UUID.randomUUID();
        var node = StorageNode.builder().id(id).name("Test").providerType(type)
                .connectionConfig("{\"endpointId\":\"test\",\"rateLimitRevision\":1}").build();
        when(nodes.lockResourceConnection(id)).thenReturn(Optional.of(node));
        when(nodes.save(node)).thenReturn(node);
        when(adapters.getAdapter(type)).thenReturn(adapter);

        TransactionSynchronizationManager.initSynchronization();
        try {
            service.updateNode(id, null, null, Map.of("endpointId", "test"), Map.of(), null, null);
            verifyNoInteractions(adapters);
            assertTrue(StorageRequestRateLimit.revisionOf(node.getConfig()) > 1);
            TransactionSynchronizationManager.getSynchronizations().forEach(callback -> callback.afterCommit());
            verify(adapter).applyRequestRateLimit(node);
        } finally {
            TransactionSynchronizationManager.clearSynchronization();
        }
    }
}
