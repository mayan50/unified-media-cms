package com.unifiedmedia.cms.content;

import com.unifiedmedia.cms.entity.*;
import com.unifiedmedia.cms.pipeline.core.VfsFile;
import com.unifiedmedia.cms.pipeline.executor.PublicationTargetLock;
import com.unifiedmedia.cms.pipeline.spi.TemporaryFileService;
import com.unifiedmedia.cms.pipeline.storage.StorageAdapterRegistry;
import com.unifiedmedia.cms.repository.AssetFileRepository;
import org.junit.jupiter.api.Test;
import java.util.*;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

class RebuildableReadingDownloadTest {
    @Test void originalWithReadingReferenceStillUsesRawDownloadInsteadOfLogicalBody() {
        var files=mock(AssetFileRepository.class);var content=mock(BookContentService.class);
        var node=StorageNode.builder().id(UUID.randomUUID()).providerType("LOCAL").build();
        var original=AssetFile.builder().publicationPurpose(null).mediaDetails(Map.of("assetRole","ORIGINAL_SOURCE")).build();
        var reference=AssetFile.builder().publicationPurpose("BOOK_DOCUMENT").mediaDetails(Map.of("rebuildableReading",true)).build();
        when(files.findAllByRemotePathAndStorageNodeId("/book.epub",node.getId())).thenReturn(List.of(original,reference));
        var service=new ManagedFileReadService(files,mock(PublicationTargetLock.class),mock(StorageAdapterRegistry.class),mock(TemporaryFileService.class),content);
        assertThat(service.borrow(node,VfsFile.builder().remotePath("/book.epub").build())).isEmpty();
        verifyNoInteractions(content);
    }
}
