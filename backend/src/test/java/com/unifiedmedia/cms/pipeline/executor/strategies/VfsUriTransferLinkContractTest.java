package com.unifiedmedia.cms.pipeline.executor.strategies;

import com.unifiedmedia.cms.entity.StorageNode;
import com.unifiedmedia.cms.pipeline.core.*;
import com.unifiedmedia.cms.pipeline.storage.*;
import com.unifiedmedia.cms.repository.StorageNodeRepository;
import com.unifiedmedia.cms.service.VfsUriResolverImpl;
import com.unifiedmedia.cms.resources.FilesystemTemporaryFileService;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.api.Test;
import java.nio.file.*;
import java.util.*;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

class VfsUriTransferLinkContractTest {
    @TempDir Path temp;

    @Test void differentLocalNodesMovingToSameActualFileNeverDeleteSource() throws Exception {
        Path source=Files.writeString(temp.resolve("same.txt"),"fixture");
        StorageNode from=StorageNode.builder().id(UUID.randomUUID()).providerType("LOCAL").build();
        StorageNode to=StorageNode.builder().id(UUID.randomUUID()).providerType("LOCAL").build();
        VfsUriResolverImpl resolver=mock(VfsUriResolverImpl.class);
        String uri="local://"+from.getId()+"/"+source;
        when(resolver.resolve(uri)).thenReturn(VfsFile.builder().storageNodeId(from.getId())
                .providerType("LOCAL").remotePath(source.toString()).fileName("same.txt").size(7L).build());
        StorageNodeRepository nodes=mock(StorageNodeRepository.class);
        when(nodes.findById(from.getId())).thenReturn(Optional.of(from));
        var strategy=new VfsUriTransferStrategy(resolver,new StorageAdapterRegistry(List.of(new LocalStorageAdapter(new com.unifiedmedia.cms.resources.LocalWriteStagingService(temp.resolve("resources").toString())))),
                nodes,new FilesystemTemporaryFileService(temp.resolve("resources").toString()));
        var result=strategy.transfer(VfsSaveCommand.fromUri(uri,MediaCategory.BOOK,AssetRole.ORIGINAL_SOURCE,
                TargetEntityType.ASSET_FILE,"same.txt",SourceFileAction.MOVE),to,source.toString());
        assertThat(Files.readString(source)).isEqualTo("fixture");
        assertThat(result.getStorageNodeId()).isEqualTo(to.getId());
    }

    @ParameterizedTest @EnumSource(value=SourceFileAction.class,names={"HARDLINK","SYMLINK"})
    void distinctLocalConnectionsStillSupportRequestedLink(SourceFileAction action) throws Exception {
        Path source=Files.writeString(temp.resolve("source.txt"),"fixture");
        Path destination=temp.resolve("output/book.txt");
        StorageNode from=StorageNode.builder().id(UUID.randomUUID()).providerType("LOCAL").build();
        StorageNode to=StorageNode.builder().id(UUID.randomUUID()).providerType("LOCAL").build();
        VfsUriResolverImpl resolver=mock(VfsUriResolverImpl.class);
        String uri="local://"+from.getId()+"/"+source;
        when(resolver.resolve(uri)).thenReturn(VfsFile.builder().storageNodeId(from.getId())
                .providerType("LOCAL").remotePath(source.toString()).fileName("source.txt").size(7L).build());
        StorageNodeRepository nodes=mock(StorageNodeRepository.class);
        when(nodes.findById(from.getId())).thenReturn(Optional.of(from));
        var strategy=new VfsUriTransferStrategy(resolver,new StorageAdapterRegistry(List.of(new LocalStorageAdapter(new com.unifiedmedia.cms.resources.LocalWriteStagingService(temp.resolve("resources").toString())))),
                nodes,new FilesystemTemporaryFileService(temp.resolve("resources").toString()));
        var result=strategy.transfer(VfsSaveCommand.fromUri(uri,MediaCategory.BOOK,AssetRole.ORIGINAL_SOURCE,
                TargetEntityType.ASSET_FILE,"book.txt",action),to,destination.toString());
        assertThat(Files.readString(destination)).isEqualTo("fixture");
        assertThat(source).exists();
        assertThat(result.getStorageNodeId()).isEqualTo(to.getId());
        if(action==SourceFileAction.SYMLINK) assertThat(Files.isSymbolicLink(destination)).isTrue();
        else assertThat(Files.isSameFile(source,destination)).isTrue();
    }

    @ParameterizedTest @EnumSource(value=SourceFileAction.class,names={"HARDLINK","SYMLINK"})
    void unsupportedRemoteLinksCopyWithoutDeletingSource(SourceFileAction action) throws Exception {
        StorageNode node=StorageNode.builder().id(UUID.randomUUID()).providerType("WEBDAV").build();
        String uri="webdav://"+node.getId()+"//books/source.txt";
        VfsUriResolverImpl resolver=mock(VfsUriResolverImpl.class);
        when(resolver.resolve(uri)).thenReturn(VfsFile.builder().storageNodeId(node.getId())
                .providerType("WEBDAV").remotePath("/books/source.txt").fileName("source.txt").size(7L).build());
        StorageNodeRepository nodes=mock(StorageNodeRepository.class);
        when(nodes.findById(node.getId())).thenReturn(Optional.of(node));
        StorageAdapter adapter=mock(StorageAdapter.class);
        when(adapter.supports()).thenReturn("WEBDAV");
        if(action==SourceFileAction.HARDLINK)
            doThrow(new UnsupportedOperationException()).when(adapter).hardlink(node,"/books/source.txt","/out/book.txt");
        else doThrow(new UnsupportedOperationException()).when(adapter).symlink(node,"/books/source.txt","/out/book.txt");
        new VfsUriTransferStrategy(resolver,new StorageAdapterRegistry(List.of(adapter)),nodes,
                new FilesystemTemporaryFileService(temp.resolve("resources").toString()))
                .transfer(VfsSaveCommand.fromUri(uri,MediaCategory.BOOK,AssetRole.ORIGINAL_SOURCE,
                        TargetEntityType.ASSET_FILE,"book.txt",action),node,"/out/book.txt");
        verify(adapter).copyTo(node,"/books/source.txt","/out/book.txt");
        verify(adapter,never()).delete(any(),anyString());
        verify(adapter,never()).downloadToSandbox(any(),any(),anyString());
    }
}
