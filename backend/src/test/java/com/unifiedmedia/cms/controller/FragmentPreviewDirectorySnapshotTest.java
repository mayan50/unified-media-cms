package com.unifiedmedia.cms.controller;

import com.unifiedmedia.cms.entity.StorageNode;
import com.unifiedmedia.cms.pipeline.core.*;
import com.unifiedmedia.cms.pipeline.spi.TemporaryFileService;
import com.unifiedmedia.cms.pipeline.storage.StorageAdapterRegistry;
import com.unifiedmedia.cms.product.*;
import com.unifiedmedia.cms.repository.StorageNodeRepository;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.test.util.ReflectionTestUtils;
import java.nio.file.*;
import java.util.*;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

class FragmentPreviewDirectorySnapshotTest {
    @TempDir Path root;

    @Test void recursiveManifestFeedsFragmentAnalysisWithoutListingParent() throws Exception {
        var nodes=mock(StorageNodeRepository.class);
        var adapters=mock(StorageAdapterRegistry.class);
        var adapter=mock(StorageAdapter.class);
        var temporary=mock(TemporaryFileService.class);
        var previews=mock(OrganizerInputPreviewService.class);
        var node=StorageNode.builder().id(UUID.randomUUID()).providerType("LOCAL").build();
        when(nodes.findById(node.getId())).thenReturn(Optional.of(node));
        when(adapters.getAdapter("LOCAL")).thenReturn(adapter);
        when(adapter.canonicalPath(node,root.toString())).thenReturn(root.toString());
        Path nested=Files.createDirectories(root.resolve("nested"));
        Path txt=Files.writeString(nested.resolve("fragment.txt"),"第一段\n正文");
        var file=VfsFile.builder().remotePath(txt.toString()).fileName("fragment.txt").format(MediaFormat.TXT).size(Files.size(txt)).build();
        UUID token=UUID.randomUUID();
        when(previews.resolve(token,node,root.toString())).thenReturn(List.of(file));
        when(adapter.downloadToSandbox(eq(node),eq(file),anyString())).thenReturn(txt);
        var controller=new FragmentPreviewController(nodes,adapters,temporary);
        ReflectionTestUtils.setField(controller,"inputPreviews",previews);
        var response=controller.preview(new FragmentPreviewController.Request(new ProductJobRequest.StoragePath(node.getId(),root.toString()),null,token));
        assertThat((List<?>)response.get("files")).hasSize(1);
        verify(adapter,never()).listFiles(any(),anyString());
    }
}
