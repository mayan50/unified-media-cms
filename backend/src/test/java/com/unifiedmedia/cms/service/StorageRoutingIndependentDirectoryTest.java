package com.unifiedmedia.cms.service;

import com.unifiedmedia.cms.entity.StorageNode;
import com.unifiedmedia.cms.entity.StorageRouting;
import com.unifiedmedia.cms.pipeline.core.StorageAdapter;
import com.unifiedmedia.cms.pipeline.core.StorageMetrics;
import com.unifiedmedia.cms.pipeline.storage.StorageAdapterRegistry;
import com.unifiedmedia.cms.repository.*;
import io.pebbletemplates.pebble.PebbleEngine;
import org.junit.jupiter.api.Test;
import java.util.*;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

class StorageRoutingIndependentDirectoryTest {
    private final StorageRoutingRepository routes=mock(StorageRoutingRepository.class);
    private final StorageNodeRepository nodes=mock(StorageNodeRepository.class);
    private final TrashFileRepository trash=mock(TrashFileRepository.class);
    private final StorageAdapter adapter=mock(StorageAdapter.class);
    private StorageRoutingService service() {
        when(adapter.supports()).thenReturn("LOCAL");
        return new StorageRoutingService(routes,mock(MediaLibraryDirectoryRepository.class),nodes,trash,mock(com.unifiedmedia.cms.content.TrashReclamation.class),new StorageAdapterRegistry(List.of(adapter)),com.unifiedmedia.cms.support.PathRenderingTestSupport.renderer(),
                mock(com.unifiedmedia.cms.content.ManagedResourceCleanup.class));
    }
    private StorageNode node() { return StorageNode.builder().id(UUID.randomUUID()).providerType("LOCAL").autoSwitchThreshold(0L).build(); }
    @Test void explicitDirectoryIsUsedForCapacityAndDoesNotSilentlyFallback() {
        var service=service(); var node=node();
        when(nodes.findById(node.getId())).thenReturn(Optional.of(node));
        when(adapter.getStorageMetrics(node,"/chosen/output")).thenReturn(new StorageMetrics(1000,100,900));
        var result=service.resolvePreferredNode(node.getId(),"/chosen/output",12);
        assertThat(result.outputDirectory()).isEqualTo("/chosen/output");
        verify(adapter).getStorageMetrics(node,"/chosen/output");
        verify(adapter,never()).getStorageMetrics(node);
        when(adapter.getStorageMetrics(node,"/chosen/output")).thenReturn(new StorageMetrics(10,10,0));
        assertThatThrownBy(()->service.resolvePreferredNode(node.getId(),"/chosen/output",12))
                .isInstanceOf(com.unifiedmedia.cms.exception.InsufficientStorageException.class);
        verifyNoInteractions(routes,trash);
    }
    @Test void rulesJoinRelativePublicationPathToIndependentDirectory() {
        var service=service(); var node=node();
        var route=StorageRouting.builder().id(UUID.randomUUID()).primaryNode(node).outputDirectory("/chosen/output")
                .mediaCategory("ALL").attachmentRole("ALL").pathTemplate("books/book.epub").priority(0).build();
        when(routes.findAll()).thenReturn(List.of(route));
        var result=service.resolve("BOOK","EPUB_CONVERTED",Map.of());
        assertThat(result.relativePath()).isEqualTo("/chosen/output/books/book.epub");
        assertThat(result.outputDirectory()).isEqualTo("/chosen/output");
    }
    @Test void remoteQuotaBelowThresholdFallsBackOnlyToConfiguredMatchingDirectory(){
        var cloud=StorageNode.builder().id(UUID.randomUUID()).providerType("CLOUD115").autoSwitchThreshold(500L).build();
        var local=node();var remote=mock(StorageAdapter.class);when(remote.supports()).thenReturn("CLOUD115");when(adapter.supports()).thenReturn("LOCAL");
        when(remote.getStorageMetrics(cloud,"/cloud-output")).thenReturn(new StorageMetrics(1000,700,300));
        when(adapter.getStorageMetrics(local,"/local-output")).thenReturn(new StorageMetrics(2000,500,1500));
        when(routes.findAll()).thenReturn(List.of(
            StorageRouting.builder().primaryNode(cloud).mediaCategory("BOOK").attachmentRole("EPUB_CONVERTED").outputDirectory("/cloud-output").pathTemplate("book.epub").priority(1).build(),
            StorageRouting.builder().primaryNode(local).mediaCategory("ALL").attachmentRole("ALL").outputDirectory("/local-output").pathTemplate("fallback.epub").build()));
        var service=new StorageRoutingService(routes,mock(MediaLibraryDirectoryRepository.class),nodes,trash,mock(com.unifiedmedia.cms.content.TrashReclamation.class),new StorageAdapterRegistry(List.of(adapter,remote)),com.unifiedmedia.cms.support.PathRenderingTestSupport.renderer(),mock(com.unifiedmedia.cms.content.ManagedResourceCleanup.class));
        var selected=service.resolveWithOverflow("BOOK","EPUB_CONVERTED",Map.of(),50);
        assertThat(selected.storageNode().getId()).isEqualTo(local.getId());assertThat(selected.relativePath()).isEqualTo("/local-output/fallback.epub");
        when(nodes.findById(cloud.getId())).thenReturn(Optional.of(cloud));
        assertThatThrownBy(()->service.resolvePreferredNode(cloud.getId(),"/cloud-output",50)).isInstanceOf(com.unifiedmedia.cms.exception.InsufficientStorageException.class);
    }

}
