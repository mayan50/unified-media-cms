package com.unifiedmedia.cms.service;
import com.unifiedmedia.cms.content.BookContentLocation;
import com.unifiedmedia.cms.entity.*;
import com.unifiedmedia.cms.pipeline.core.*;
import com.unifiedmedia.cms.pipeline.storage.*;
import com.unifiedmedia.cms.repository.StorageRoutingRepository;
import org.junit.jupiter.api.Test;
import java.util.*;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;
class StorageCapacityServiceTest {
 final StorageAdapterRegistry adapters=mock(StorageAdapterRegistry.class);
 final StorageRoutingRepository routes=mock(StorageRoutingRepository.class);
 final BookContentLocation resources=mock(BookContentLocation.class);
 final StorageCapacityService service=new StorageCapacityService(adapters,routes,resources);
 final StorageNode node=StorageNode.builder().id(UUID.randomUUID()).providerType("LOCAL").build();
 final StorageAdapter adapter=mock(StorageAdapter.class);
 @Test void localUsesActualConfiguredDirectoryAndNeverAsksForAmbiguousConnectionCapacity(){
  when(resources.capacityDirectories(node)).thenReturn(Set.of("/chosen/body"));when(adapters.getAdapter("LOCAL")).thenReturn(adapter);
  when(adapter.getStorageMetrics(node,"/chosen/body")).thenReturn(new StorageMetrics(1000,200,800));
  var result=service.read(node);assertThat(result.availableCapacity()).isEqualTo(800);assertThat(result.directories()).extracting(StorageCapacityService.Directory::path).containsExactly("/chosen/body");verify(adapter,never()).getStorageMetrics(node);
 }
 @Test void distinctDirectoriesRemainSeparateAndDuplicatePathsAreNotProbedTwice(){
  when(resources.capacityDirectories(node)).thenReturn(Set.of("/first"));when(adapters.getAdapter("LOCAL")).thenReturn(adapter);
  when(routes.findAll()).thenReturn(List.of(StorageRouting.builder().primaryNode(node).outputDirectory("/first").build(),StorageRouting.builder().primaryNode(node).outputDirectory("/second").build()));
  when(adapter.getStorageMetrics(node,"/first")).thenReturn(new StorageMetrics(1000,200,800));when(adapter.getStorageMetrics(node,"/second")).thenReturn(new StorageMetrics(2000,1700,300));
  var result=service.read(node);assertThat(result.state()).isEqualTo("DIRECTORIES");assertThat(result.totalCapacity()).isEqualTo(-1);assertThat(result.directories()).extracting(StorageCapacityService.Directory::availableCapacity).containsExactly(800L,300L);verify(adapter,times(1)).getStorageMetrics(node,"/first");
 }
 @Test void unusedLocalConnectionDoesNotGuessAnUnrelatedDisk(){
  when(resources.capacityDirectories(node)).thenReturn(Set.of());assertThat(service.read(node).state()).isEqualTo("NO_DIRECTORY");verifyNoInteractions(adapters);
 }
 @Test void failedProbeAndUnsupportedQuotaAreDifferentFromUnknown(){
  var cloud=StorageNode.builder().id(UUID.randomUUID()).providerType("CLOUD115").build();when(adapters.getAdapter("CLOUD115")).thenReturn(adapter);
  when(adapter.getStorageMetrics(cloud)).thenThrow(new IllegalStateException("private transport message"));assertThat(service.read(cloud).state()).isEqualTo("FAILED");
  doReturn(new StorageMetrics(-1,-1,-1)).when(adapter).getStorageMetrics(cloud);assertThat(service.read(cloud).state()).isEqualTo("UNKNOWN");
  doThrow(new UnsupportedOperationException()).when(adapter).getStorageMetrics(cloud);assertThat(service.read(cloud).state()).isEqualTo("UNSUPPORTED");
 }
}
