package com.unifiedmedia.cms.library.text;

import com.unifiedmedia.cms.entity.*;
import com.unifiedmedia.cms.repository.*;
import com.unifiedmedia.cms.library.service.CollectionMetadataService;
import com.unifiedmedia.cms.pipeline.storage.StorageAdapterRegistry;
import com.unifiedmedia.cms.pipeline.spi.TemporaryFileService;
import jakarta.persistence.EntityManager;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;
import java.nio.file.*;
import java.util.*;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

class TextVariantServiceTest {
    @TempDir Path root;
    UUID assetId=UUID.randomUUID(),libraryId=UUID.randomUUID(),groupId=UUID.randomUUID();
    CollectionGroupRepository groups=mock(CollectionGroupRepository.class);
    CollectionFileRepository links=mock(CollectionFileRepository.class);
    AssetFileRepository files=mock(AssetFileRepository.class);
    StorageNodeRepository nodes=mock(StorageNodeRepository.class);
    MediaLibraryDirectoryRepository directories=mock(MediaLibraryDirectoryRepository.class);
    StorageAdapterRegistry adapters=mock(StorageAdapterRegistry.class,RETURNS_DEEP_STUBS);
    TemporaryFileService temporary=mock(TemporaryFileService.class);
    CollectionMetadataService metadata=mock(CollectionMetadataService.class);
    EntityManager em=mock(EntityManager.class);
    TextVariantService service;
    CollectionGroup owner,sibling,otherLibrary;
    @BeforeEach void setup(){
        service=new TextVariantService(groups,links,files,nodes,directories,adapters,temporary,metadata,em);
        owner=CollectionGroup.builder().id(groupId).assetId(assetId).libraryId(libraryId).title("same work").metadataRevision(1).versionTraits(Map.of()).build();
        sibling=CollectionGroup.builder().id(UUID.randomUUID()).assetId(assetId).libraryId(libraryId).title("edition two").build();
        otherLibrary=CollectionGroup.builder().id(UUID.randomUUID()).assetId(assetId).libraryId(UUID.randomUUID()).build();
        when(groups.findById(groupId)).thenReturn(Optional.of(owner));when(groups.findByAssetId(assetId)).thenReturn(List.of(owner,sibling,otherLibrary));
    }
    private AssetFile candidate(CollectionGroup g,String text,String provider) throws Exception {
        Path path=Files.writeString(root.resolve(UUID.randomUUID()+".txt"),text);var node=StorageNode.builder().id(UUID.randomUUID()).providerType(provider).build();
        var f=AssetFile.builder().id(UUID.randomUUID()).assetId(g.getAssetId()).storageNodeId(node.getId()).remotePath(path.toString()).fileName(path.getFileName().toString()).mediaFormat("TXT").contentEncoding("IDENTITY").contentHash(com.unifiedmedia.cms.pipeline.core.DigestUtil.computeContentHash(path)).build();
        when(files.findById(f.getId())).thenReturn(Optional.of(f));when(links.findByGroupIdOrderByPositionAsc(g.getId())).thenReturn(List.of(CollectionFile.builder().assetFileId(f.getId()).groupId(g.getId()).build()));when(nodes.findById(node.getId())).thenReturn(Optional.of(node));
        when(adapters.getAdapter(provider).downloadToSandbox(eq(node),any(),any())).thenReturn(path);return f;
    }
    @Test void otherLibraryNeverBecomesComparisonCandidate() throws Exception {
        var a=candidate(owner,"text","LOCAL");var b=candidate(sibling,"other","LOCAL");candidate(otherLibrary,"secret","LOCAL");
        assertThat(service.candidates(groupId)).extracting(TextVariantService.Candidate::fileId).containsExactly(a.getId(),b.getId());
        assertThat(service.candidates(groupId)).extracting(TextVariantService.Candidate::selectable).containsExactly(true,false);
    }
    @Test void changedSourceRejectsBeforeReturningMisleadingComparison() throws Exception {
        var a=candidate(owner,"first","LOCAL");var b=candidate(sibling,"second","LOCAL");Files.writeString(Path.of(a.getRemotePath()),"changed");
        assertThatThrownBy(()->service.compare(groupId,new TextVariantService.Request(a.getId(),b.getId()))).hasMessageContaining("变化");verifyNoInteractions(metadata);
    }
    @Test void borrowedRemoteSourceIsReleasedEvenOnBadHash() throws Exception {
        var a=candidate(owner,"first","CLOUD115");var b=candidate(sibling,"second","LOCAL");Files.writeString(Path.of(a.getRemotePath()),"changed");
        assertThatThrownBy(()->service.compare(groupId,new TextVariantService.Request(a.getId(),b.getId()))).hasMessageContaining("变化");verify(temporary).releaseFile(Path.of(a.getRemotePath()));
    }
    @Test void compareReturnsEvidenceButNeverChangesSelection() throws Exception {
        var a=candidate(owner,"same body\n【下载广告】https://example.invalid","LOCAL");var b=candidate(sibling,"same body","LOCAL");
        var result=service.compare(groupId,new TextVariantService.Request(a.getId(),b.getId()));assertThat(result.evidence().kind()).isEqualTo("AD_ONLY");assertThat(result.token()).hasSize(64);
        assertThat(owner.getVersionTraits()).isEmpty();verify(groups,never()).saveAndFlush(any());verifyNoInteractions(metadata,temporary);
    }
    @Test void siblingComparisonCannotBecomeForeignGroupSelection() throws Exception {
        var a=candidate(owner,"left","LOCAL");var b=candidate(sibling,"right","LOCAL");
        var comparison=service.compare(groupId,new TextVariantService.Request(a.getId(),b.getId()));
        when(em.find(eq(CollectionGroup.class),eq(groupId),any(jakarta.persistence.LockModeType.class))).thenReturn(owner);
        assertThatThrownBy(()->service.select(groupId,new TextVariantService.Selection(a.getId(),b.getId(),b.getId(),comparison.token()))).hasMessageContaining("只能选用");
        verifyNoInteractions(metadata);assertThat(owner.getVersionTraits()).isEmpty();
    }
    @Test void newerGroupChoiceRejectsStaleComparisonToken() throws Exception {
        var a=candidate(owner,"left","LOCAL");var b=candidate(sibling,"right","LOCAL");
        var comparison=service.compare(groupId,new TextVariantService.Request(a.getId(),b.getId()));owner.setMetadataRevision(2);
        when(em.find(eq(CollectionGroup.class),eq(groupId),any(jakarta.persistence.LockModeType.class))).thenReturn(owner);
        assertThatThrownBy(()->service.select(groupId,new TextVariantService.Selection(a.getId(),b.getId(),a.getId(),comparison.token()))).hasMessageContaining("依据已变化");
        verifyNoInteractions(metadata);
    }
    @Test void explicitSelectionStoresPortablePathAndHashWithoutChangingFiles() throws Exception {
        var a=candidate(owner,"left","LOCAL");var b=candidate(sibling,"right","LOCAL");
        var comparison=service.compare(groupId,new TextVariantService.Request(a.getId(),b.getId()));
        when(em.find(eq(CollectionGroup.class),eq(groupId),any(jakarta.persistence.LockModeType.class))).thenReturn(owner);
        when(directories.findByLibraryId(libraryId)).thenReturn(List.of(MediaLibraryDirectory.builder().storageNodeId(a.getStorageNodeId()).rootPath(root.toString()).role("MEDIA_FORMAL").build()));
        when(metadata.syncManifest(groupId)).thenReturn(Map.of("syncState","SYNCED"));
        service.select(groupId,new TextVariantService.Selection(a.getId(),b.getId(),a.getId(),comparison.token()));
        assertThat(owner.getVersionTraits()).containsEntry("preferredReadingFileId",a.getId().toString());
        assertThat((Map<?,?>)owner.getVersionTraits().get("readingSelection")).isEqualTo(Map.of("rootRelativePath",a.getFileName(),"sha256",a.getContentHash()));
        assertThat(Files.readString(Path.of(a.getRemotePath()))).isEqualTo("left");assertThat(Files.readString(Path.of(b.getRemotePath()))).isEqualTo("right");
        verify(groups).saveAndFlush(owner);verifyNoInteractions(temporary);
    }
    @Test void matchingKnownTitleAuthorAddsReadOnlyIdentityCandidateWithoutMergingAssets() throws Exception {
        owner.setAdoptedMetadata(Map.of("title","同一题名","author","已知作者"));
        sibling.setAssetId(UUID.randomUUID());sibling.setAdoptedMetadata(Map.of("title"," 同一题名 ","authors",List.of("已知作者")));
        when(groups.findByAssetId(assetId)).thenReturn(List.of(owner));when(groups.findByLibraryIdOrderByTitleAscCreatedAtAsc(libraryId)).thenReturn(List.of(owner,sibling));
        UUID oldOwner=sibling.getAssetId();var a=candidate(owner,"正文\n【下载广告】https://example.invalid","LOCAL");var b=candidate(sibling,"正文","LOCAL");
        var found=service.candidates(groupId);assertThat(found).hasSize(2);assertThat(found.get(1).identityConfirmed()).isFalse();assertThat(found.get(1).selectable()).isFalse();
        assertThat(service.compare(groupId,new TextVariantService.Request(a.getId(),b.getId())).evidence().kind()).isEqualTo("AD_ONLY");
        assertThat(sibling.getAssetId()).isEqualTo(oldOwner);verify(groups,never()).saveAndFlush(any());verifyNoInteractions(metadata);
    }
    @Test void differentOrUnknownAuthorDoesNotCreateSameTitleCandidate() throws Exception {
        owner.setAdoptedMetadata(Map.of("title","同一题名","author","甲作者"));
        sibling.setAssetId(UUID.randomUUID());sibling.setAdoptedMetadata(Map.of("title","同一题名","author","乙作者"));
        var unknown=CollectionGroup.builder().id(UUID.randomUUID()).assetId(UUID.randomUUID()).libraryId(libraryId).adoptedMetadata(Map.of("title","同一题名","author","Unknown Author")).build();
        when(groups.findByAssetId(assetId)).thenReturn(List.of(owner));when(groups.findByLibraryIdOrderByTitleAscCreatedAtAsc(libraryId)).thenReturn(List.of(owner,sibling,unknown));
        var ownFile=candidate(owner,"正文","LOCAL");candidate(sibling,"其他正文","LOCAL");candidate(unknown,"未知正文","LOCAL");
        assertThat(service.candidates(groupId)).extracting(TextVariantService.Candidate::fileId).containsExactly(ownFile.getId());
        owner.setAdoptedMetadata(Map.of("title","同一题名","author","作者未知"));assertThat(service.candidates(groupId)).hasSize(1);
    }
}
