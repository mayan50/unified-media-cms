package com.unifiedmedia.cms.library;

import com.unifiedmedia.cms.entity.*;
import com.unifiedmedia.cms.library.manifest.*;
import com.unifiedmedia.cms.library.dto.LibraryViews.FileView;
import com.unifiedmedia.cms.library.service.*;
import com.unifiedmedia.cms.library.store.*;
import com.unifiedmedia.cms.pipeline.core.*;
import com.unifiedmedia.cms.pipeline.storage.StorageAdapterRegistry;
import com.unifiedmedia.cms.repository.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.test.util.ReflectionTestUtils;
import java.nio.file.*;
import java.util.*;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.mockito.ArgumentMatchers.*;

/** Actual local bytes, real codec, mocked persistence; no external services or pretend PG claim. */
class SupplementResourceFlowTest {
    @TempDir Path root;
    @Test void legacyFileAndExplicitSupplementSurviveManifestRoundTripWithoutUnknownSecrets() {
        var legacy=new CollectionManifest.FilePortable(null,"body.txt","body.txt","a".repeat(64),1,"TXT","text/plain","FORMAL_MEDIA",0,null);
        var extra=new CollectionManifest.FilePortable(null,"extras/interview.mp4","interview.mp4","b".repeat(64),2,"MP4","video/mp4","FORMAL_MEDIA",1,null,
                Map.of("kind","INTERVIEW","title","作者访谈","description","版本访谈","token","never-export","oldId",UUID.randomUUID().toString()));
        var manifest=new CollectionManifest(CollectionManifest.KIND,2,"2026-11-14",new CollectionManifest.LibraryPortable("书库",List.of()),
                new CollectionManifest.GroupPortable("work","group","作品","BOOK","SINGLE","ACTIVE",Map.of(),Map.of(),Map.of(),List.of(),false,1,null),List.of(),List.of(legacy,extra));
        var codec=new ManifestCodec();var bytes=codec.write(manifest);var read=codec.read(bytes);
        assertThat(read.groupFiles().get(0).supplement()).isEmpty();
        assertThat(read.groupFiles().get(1).supplement()).containsEntry("kind","INTERVIEW").containsEntry("title","作者访谈");
        assertThat(codec.asUtf8(bytes)).doesNotContain("never-export","oldId","token");
    }
    @Test void unsupportedKindIsNotGuessedFromFileName() {
        assertThat(SupplementMetadata.from(null)).isEmpty();
        assertThatThrownBy(()->SupplementMetadata.from(Map.of("kind","BOOK","title","soundtrack.mp3"))).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(()->SupplementMetadata.from(Map.of("kind","TRAILER","title",List.of("bad")))).isInstanceOf(IllegalArgumentException.class);
    }
    @Test void restoreRegistersSupplementOnSameAssetAndQueryReturnsVerifiedOpenLink() throws Exception {
        Path extra=root.resolve("extras/interview.mp4");Files.createDirectories(extra.getParent());Files.write(extra,new byte[]{1,2,3,4});String sha=DigestUtil.computeContentHash(extra);
        UUID groupId=UUID.randomUUID(),assetId=UUID.randomUUID(),nodeId=UUID.randomUUID();
        var library=MediaLibrary.builder().id(UUID.randomUUID()).build();var group=CollectionGroup.builder().id(groupId).assetId(assetId).build();
        var node=StorageNode.builder().id(nodeId).name("本地").providerType("LOCAL").build();
        var directory=MediaLibraryDirectory.builder().storageNodeId(nodeId).rootPath(root.toString()).build();
        var nodes=mock(StorageNodeRepository.class);var links=mock(CollectionFileRepository.class);var files=mock(AssetFileRepository.class);
        when(nodes.findById(nodeId)).thenReturn(Optional.of(node));when(links.findByGroupIdOrderByPositionAsc(groupId)).thenReturn(List.of());
        var captured=new ArrayList<AssetFile>();var capturedLinks=new ArrayList<CollectionFile>();
        when(files.save(any())).thenAnswer(i->{AssetFile f=i.getArgument(0);f.setId(UUID.randomUUID());captured.add(f);return f;});
        when(links.save(any())).thenAnswer(i->{CollectionFile f=i.getArgument(0);f.setId(UUID.randomUUID());capturedLinks.add(f);return f;});
        var trash=mock(com.unifiedmedia.cms.repository.TrashFileRepository.class);
        var restore=new LibraryRestoreService(null,null,nodes,null,null,null,links,files,new ManifestCodec(),null,null,trash,null);
        var claim=new CollectionManifest.FilePortable(null,"extras/interview.mp4","interview.mp4",sha,4,"MP4","video/mp4","FORMAL_MEDIA",0,null,Map.of("kind","INTERVIEW","title","作者访谈"));
        Object status=ReflectionTestUtils.invokeMethod(restore,"restoreFile",library,group,null,claim,directory);
        assertThat(status.toString()).isEqualTo("RESTORED");assertThat(captured).hasSize(1);var actual=captured.get(0);
        assertThat(actual.getAssetId()).isEqualTo(assetId);assertThat(actual.getMediaDetails()).containsEntry("supplement",claim.supplement());
        when(files.findById(actual.getId())).thenReturn(Optional.of(actual));var adapters=mock(StorageAdapterRegistry.class);var adapter=mock(StorageAdapter.class);
        when(adapters.getAdapter("LOCAL")).thenReturn(adapter);when(adapter.exists(node,extra.toString())).thenReturn(true);
        var resolver=mock(VfsUriResolver.class);when(resolver.toProxyUrl(anyString())).thenReturn("/api/vfs/proxy?uri=verified-file");
        var query=new CollectionQueryService(null,null,null,null,files,null,nodes,null,adapters,resolver,null,null);
        FileView view=ReflectionTestUtils.invokeMethod(query,"toFileView",capturedLinks.get(0));
        assertThat(view.supplement()).containsEntry("kind","INTERVIEW").containsEntry("title","作者访谈");
        assertThat(view.contentAccessible()).isTrue();assertThat(view.openUrl()).isNotBlank();assertThat(view.accessState()).isEqualTo("VERIFIED");
        assertThat(extra).hasBinaryContent(new byte[]{1,2,3,4});
    }
}
