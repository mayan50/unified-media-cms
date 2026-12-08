package com.unifiedmedia.cms.library.text;

import com.unifiedmedia.cms.entity.*;
import com.unifiedmedia.cms.library.service.CollectionMetadataService;
import com.unifiedmedia.cms.pipeline.core.StorageAdapter;
import com.unifiedmedia.cms.pipeline.spi.TemporaryFileService;
import com.unifiedmedia.cms.pipeline.storage.StorageAdapterRegistry;
import com.unifiedmedia.cms.repository.*;
import jakarta.persistence.EntityManager;
import jakarta.persistence.LockModeType;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;
import java.nio.file.*;
import java.util.*;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.mockito.ArgumentMatchers.*;

class TextAssemblyServiceTest {
    @TempDir Path root;
    final CollectionGroupRepository groups=mock(CollectionGroupRepository.class);
    final CollectionFileRepository links=mock(CollectionFileRepository.class);
    final AssetFileRepository files=mock(AssetFileRepository.class);
    final MediaLibraryDirectoryRepository directories=mock(MediaLibraryDirectoryRepository.class);
    final StorageNodeRepository nodes=mock(StorageNodeRepository.class);
    final StorageAdapterRegistry adapters=mock(StorageAdapterRegistry.class);
    final TemporaryFileService temp=mock(TemporaryFileService.class);
    final CollectionMetadataService metadata=mock(CollectionMetadataService.class);
    final EntityManager em=mock(EntityManager.class);
    final StorageAdapter adapter=mock(StorageAdapter.class);
    final List<CollectionFile> owned=new ArrayList<>();
    final Map<UUID,AssetFile> registered=new LinkedHashMap<>();
    CollectionGroup group;StorageNode node;TextAssemblyService service; Path published;
    @BeforeEach void setup() throws Exception {
        group=CollectionGroup.builder().id(UUID.randomUUID()).libraryId(UUID.randomUUID()).assetId(UUID.randomUUID()).metadataRevision(2).versionTraits(new HashMap<>()).syncState("SYNCED").build();
        node=StorageNode.builder().id(UUID.randomUUID()).providerType("LOCAL").build();
        when(groups.findById(group.getId())).thenReturn(Optional.of(group));when(em.find(CollectionGroup.class,group.getId(),LockModeType.PESSIMISTIC_WRITE)).thenReturn(group);
        when(links.findByGroupIdOrderByPositionAsc(group.getId())).thenAnswer(i->new ArrayList<>(owned));
        when(files.findById(any())).thenAnswer(i->Optional.ofNullable(registered.get(i.getArgument(0))));
        when(nodes.findById(node.getId())).thenReturn(Optional.of(node));when(adapters.getAdapter("LOCAL")).thenReturn(adapter);
        when(directories.findByLibraryId(group.getLibraryId())).thenReturn(List.of(MediaLibraryDirectory.builder().storageNodeId(node.getId()).rootPath(root.toString()).role("MEDIA_FORMAL").build()));
        when(temp.createStagingFile()).thenAnswer(i->Files.createTempFile(root,"stage",".txt"));
        when(adapter.downloadToSandbox(eq(node),any(),any())).thenAnswer(i->Path.of(((com.unifiedmedia.cms.pipeline.core.VfsFile)i.getArgument(1)).getRemotePath()));
        when(adapter.publishFromSandbox(eq(node),any(),any(),any())).thenAnswer(i->{published=Path.of((String)i.getArgument(2));Files.createDirectories(published.getParent());Files.copy((Path)i.getArgument(1),published);return published.toString();});
        when(files.save(any())).thenAnswer(i->{AssetFile f=i.getArgument(0);f.setId(UUID.randomUUID());registered.put(f.getId(),f);return f;});
        when(links.save(any())).thenAnswer(i->{CollectionFile f=i.getArgument(0);owned.add(f);return f;});
        when(metadata.syncManifest(group.getId())).thenReturn(Map.of("syncState","SYNCED"));
        service=new TextAssemblyService(groups,links,files,directories,nodes,adapters,temp,metadata,em);
    }
    AssetFile source(String name,String text) throws Exception {
        Path path=root.resolve(name);Files.writeString(path,text);
        AssetFile file=AssetFile.builder().id(UUID.randomUUID()).assetId(group.getAssetId()).storageNodeId(node.getId()).fileName(name).remotePath(path.toString()).mediaFormat("TXT").contentHash(com.unifiedmedia.cms.pipeline.core.DigestUtil.computeContentHash(path)).build();
        registered.put(file.getId(),file);owned.add(CollectionFile.builder().groupId(group.getId()).assetFileId(file.getId()).build());return file;
    }
    TextAssemblyService.Request request(List<UUID> ids,String hash){return new TextAssemblyService.Request(ids,true,List.of(),true,hash);}
    @Test void newOutputAndUndoNeverModifyOriginals() throws Exception {
        var a=source("part1.txt","甲正文\n【下载广告】https://ads.invalid");var b=source("part2.txt","乙正文");var ids=List.of(a.getId(),b.getId());
        var preview=service.preview(group.getId(),request(ids,null));
        var result=service.create(group.getId(),request(ids,preview.hash()));UUID out=(UUID)result.get("fileId");
        assertThat(Files.readString(published)).isEqualTo("甲正文\n\n乙正文");assertThat(Files.readString(Path.of(a.getRemotePath()))).contains("【下载广告】");
        assertThat(group.getVersionTraits()).containsEntry("preferredReadingFileId",out.toString());
        when(links.findByAssetFileId(out)).thenReturn(owned.stream().filter(f->out.equals(f.getAssetFileId())).findFirst());
        service.undo(group.getId(),out);
        assertThat(group.getVersionTraits()).doesNotContainKey("preferredReadingFileId");assertThat(published).exists();assertThat(Path.of(b.getRemotePath())).exists();verify(adapter,never()).delete(any(),any());
    }
    @Test void sourceChangeAfterPreviewRejectsBeforePublication() throws Exception {
        var a=source("part.txt","原正文");var ids=List.of(a.getId());var preview=service.preview(group.getId(),request(ids,null));Files.writeString(Path.of(a.getRemotePath()),"已改变");
        assertThatThrownBy(()->service.create(group.getId(),request(ids,preview.hash()))).isInstanceOf(IllegalArgumentException.class).hasMessageContaining("变化");verify(adapter,never()).publishFromSandbox(any(),any(),any(),any());
    }
    @Test void fileFromAnotherGroupCannotBeRead() throws Exception {
        var a=source("part.txt","原正文");owned.clear();
        assertThatThrownBy(()->service.preview(group.getId(),request(List.of(a.getId()),null))).isInstanceOf(IllegalArgumentException.class).hasMessageContaining("不属于");verify(adapter,never()).downloadToSandbox(any(),any(),any());
    }
    @Test void importedPortableAssemblyCanBeUnselectedWithoutForeignFileIds() throws Exception {
        var original=source("original.txt","原正文");
        var derived=source("merged.txt","净化正文");
        derived.setMediaDetails(Map.of("restoredFromManifest",true,"rootRelativePath",".umc/derived/merged.txt"));
        group.setVersionTraits(Map.of("preferredReadingFileId",derived.getId().toString(),"textAssembly",Map.of("sha256",derived.getContentHash(),"outputRelativePath",".umc/derived/merged.txt")));
        when(links.findByAssetFileId(derived.getId())).thenReturn(owned.stream().filter(f->derived.getId().equals(f.getAssetFileId())).findFirst());
        service.undo(group.getId(),derived.getId());
        assertThat(group.getVersionTraits()).doesNotContainKey("preferredReadingFileId");
        assertThat(Path.of(original.getRemotePath())).exists();assertThat(Path.of(derived.getRemotePath())).exists();
        verify(adapter,never()).delete(any(),any());
    }
    @Test void undoDoesNotOverrideALaterPreference() throws Exception {
        var a=source("part.txt","原正文");var ids=List.of(a.getId());var preview=service.preview(group.getId(),request(ids,null));var result=service.create(group.getId(),request(ids,preview.hash()));UUID out=(UUID)result.get("fileId");
        when(links.findByAssetFileId(out)).thenReturn(owned.stream().filter(f->out.equals(f.getAssetFileId())).findFirst());
        group.setVersionTraits(Map.of("preferredReadingFileId",UUID.randomUUID().toString()));
        assertThatThrownBy(()->service.undo(group.getId(),out)).isInstanceOf(IllegalArgumentException.class).hasMessageContaining("选用已变化");assertThat(published).exists();
    }
}
