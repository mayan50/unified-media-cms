package com.unifiedmedia.cms.library;

import com.unifiedmedia.cms.library.store.StorageMetadataLocationStore;
import com.unifiedmedia.cms.entity.StorageNode;
import com.unifiedmedia.cms.pipeline.core.StorageAdapter;
import com.unifiedmedia.cms.pipeline.core.VfsFile;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import java.nio.file.*;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class PortableLibraryStorageTest {
    @TempDir Path temp;
    StorageNode node=StorageNode.builder().id(UUID.randomUUID()).name("new-device-account").providerType("QUARK").build();
    StorageAdapter adapter=mock(StorageAdapter.class);
    @Test void resolvesPortableNamesUnderCurrentRemoteIdsWithoutBodyDownload() {
        when(adapter.listFiles(node,"/100")).thenReturn(List.of(VfsFile.builder().isDirectory(true).fileName("作品").remotePath("/100/301").build()));
        when(adapter.listFiles(node,"/100/301")).thenReturn(List.of(VfsFile.builder().fileName("正文.epub").remotePath("/100/301/302").size(123L).build()));
        var store=new StorageMetadataLocationStore(node,adapter,"/100");
        assertEquals("/100/301/302",store.locate("作品/正文.epub").orElseThrow().getRemotePath());
        verify(adapter,never()).downloadToSandbox(any(),any(),any());
    }
    @Test void duplicateNamesAreExplicitAndTraversalRejected() {
        var file=VfsFile.builder().fileName("same.json").remotePath("/100/301").build();
        when(adapter.listFiles(node,"/100")).thenReturn(List.of(file,file));
        var store=new StorageMetadataLocationStore(node,adapter,"/100");
        assertThrows(IllegalStateException.class,()->store.read("same.json"));
        for(String path:List.of("../secret","/absolute","a/../b","a\\b"))assertThrows(IllegalArgumentException.class,()->store.locate(path));
    }
    @Test void metadataBorrowedFromManagedCacheRemainsAfterRead() throws Exception {
        Path cached=temp.resolve("cache.json");Files.writeString(cached,"metadata");
        var file=VfsFile.builder().fileName("meta.json").remotePath("/100/301").size(8L).build();
        when(adapter.listFiles(node,"/100")).thenReturn(List.of(file));when(adapter.downloadToSandbox(node,file,"library-metadata")).thenReturn(cached);
        assertEquals("metadata",new String(new StorageMetadataLocationStore(node,adapter,"/100").read("meta.json")));
        assertTrue(Files.exists(cached));
    }
    @Test void writesUseExistingAdapterAndReleaseOnlyTheirOwnTemporaryFile() throws Exception {
        var store=new StorageMetadataLocationStore(node,adapter,"/100");
        Path[] observed=new Path[1];
        when(adapter.publishFromSandbox(eq(node),any(),eq("/100/.umc/a.json"),eq("a.json"))).thenAnswer(call->{
            observed[0]=call.getArgument(1);assertEquals("{}",Files.readString(observed[0]));return "/100/301";
        });
        store.write(".umc/a.json","{}".getBytes());assertNotNull(observed[0]);assertFalse(Files.exists(observed[0]));
        node.setIsReadonly(true);assertThrows(IllegalStateException.class,()->store.write("a.json",new byte[0]));
    }
}
