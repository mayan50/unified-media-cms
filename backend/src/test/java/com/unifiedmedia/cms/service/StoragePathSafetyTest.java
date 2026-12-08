package com.unifiedmedia.cms.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.unifiedmedia.cms.entity.StorageNode;
import com.unifiedmedia.cms.entity.TrashFile;
import com.unifiedmedia.cms.pipeline.core.StorageAdapter;
import com.unifiedmedia.cms.pipeline.storage.StorageAdapterRegistry;
import com.unifiedmedia.cms.repository.*;
import com.unifiedmedia.cms.websocket.WebSocketOpsEventPublisher;
import org.junit.jupiter.api.Test;
import org.springframework.web.server.ResponseStatusException;
import java.util.List;
import java.util.UUID;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

class StoragePathSafetyTest {
    private final SysOpsJobRepository jobs = mock(SysOpsJobRepository.class);
    private final SysOpsTaskRepository tasks = mock(SysOpsTaskRepository.class);
    private final AssetFileRepository files = mock(AssetFileRepository.class);
    private final AssetAttachmentRepository attachments = mock(AssetAttachmentRepository.class);
    private final StorageNodeRepository nodes = mock(StorageNodeRepository.class);
    private final TrashFileRepository trash = mock(TrashFileRepository.class);
    private final PipelineTaskRepository pipeline = mock(PipelineTaskRepository.class);
    private final StorageAdapter adapter = mock(StorageAdapter.class);
    private final com.unifiedmedia.cms.content.TrashReclamation reclamation=mock(com.unifiedmedia.cms.content.TrashReclamation.class);
    private SysOpsService service() {
        when(adapter.supports()).thenReturn("WEBDAV");
        return new SysOpsService(jobs, tasks, files, attachments, nodes, trash, reclamation, pipeline,
                mock(WebSocketOpsEventPublisher.class), new ObjectMapper(), new StorageAdapterRegistry(List.of(adapter)),
                mock(com.unifiedmedia.cms.content.ManagedResourceCleanup.class));
    }
    @Test void migrationWithoutApprovedDestinationFailsBeforeAnyStateOrFileChange() {
        var service = service();
        assertThatThrownBy(() -> service.createStorageMigrationJob(UUID.randomUUID(), UUID.randomUUID(), "ALL"))
                .isInstanceOf(ResponseStatusException.class).hasMessageContaining("目标目录");
        verifyNoInteractions(jobs, tasks, files, attachments, nodes, trash, pipeline);
        verify(adapter, never()).delete(any(), anyString());
    }
    @Test void garbageCollectionIsolatesFailuresAndNeverDeletesLegacyLocationsDirectly() {
        var service=service();UUID ok=UUID.randomUUID(),bad=UUID.randomUUID(),legacy=UUID.randomUUID();
        when(trash.pendingAfter(new UUID(0,0),100)).thenReturn(List.of(ok,bad,legacy));
        when(reclamation.reclaim(ok)).thenReturn(true);when(reclamation.reclaim(bad)).thenThrow(new IllegalStateException("fixture"));when(reclamation.reclaim(legacy)).thenReturn(false);
        service.scheduledTrashCleanup();
        verify(reclamation).reclaim(ok);verify(reclamation).reclaim(bad);verify(reclamation).reclaim(legacy);
        verify(adapter,never()).delete(any(),anyString());verify(trash,never()).markDeleted(any());
    }
    @Test void pendingGarbageBeyondTenThousandEntriesIsNotStarvedByEarlierRetainedRows(){
        var service=service();var page=new java.util.concurrent.atomic.AtomicInteger();var last=new UUID(2,0);
        when(trash.pendingAfter(any(),eq(100))).thenAnswer(call->{int index=page.getAndIncrement();if(index<101)return java.util.stream.IntStream.range(0,100).mapToObj(i->new UUID(1,index*100L+i)).toList();return index==101?List.of(last):List.of();});
        service.scheduledTrashCleanup();verify(reclamation).reclaim(last);
    }

}
