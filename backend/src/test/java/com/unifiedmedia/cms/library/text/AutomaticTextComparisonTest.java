package com.unifiedmedia.cms.library.text;

import com.unifiedmedia.cms.entity.*;
import com.unifiedmedia.cms.repository.*;
import com.unifiedmedia.cms.library.service.CollectionMetadataService;
import jakarta.persistence.EntityManager;
import jakarta.persistence.LockModeType;
import org.junit.jupiter.api.*;
import org.springframework.transaction.support.*;
import java.util.*;
import java.util.concurrent.atomic.AtomicBoolean;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

class AutomaticTextComparisonTest {
    CollectionGroupRepository groups=mock(CollectionGroupRepository.class);AssetFileRepository files=mock(AssetFileRepository.class);
    TextVariantService variants=mock(TextVariantService.class);CollectionMetadataService metadata=mock(CollectionMetadataService.class);
    EntityManager em=mock(EntityManager.class);TransactionTemplate transactions=mock(TransactionTemplate.class);
    UUID id=UUID.randomUUID();CollectionGroup group;AutomaticTextComparison service;AtomicBoolean stale=new AtomicBoolean();
    @BeforeEach @SuppressWarnings("unchecked") void setup() {
        group=CollectionGroup.builder().id(id).metadataRevision(4).versionTraits(Map.of()).build();
        service=new AutomaticTextComparison(groups,files,variants,metadata,em,transactions);
        when(groups.findById(id)).thenReturn(Optional.of(group));when(em.find(CollectionGroup.class,id,LockModeType.PESSIMISTIC_WRITE)).thenReturn(group);
        when(transactions.execute(any())).thenAnswer(call->{if(stale.get())group.setMetadataRevision(5);return ((TransactionCallback<Object>)call.getArgument(0)).doInTransaction(mock(org.springframework.transaction.TransactionStatus.class));});
        when(metadata.syncManifest(id)).thenReturn(Map.of("syncState","SYNCED"));
    }
    private TextVariantService.Candidate add(UUID groupId,String role) {
        UUID fileId=UUID.randomUUID();when(files.findById(fileId)).thenReturn(Optional.of(AssetFile.builder().id(fileId).mediaDetails(Map.of("assetRole",role)).build()));
        return new TextVariantService.Candidate(fileId,groupId,"book","/old/device/name.txt","a".repeat(64),groupId.equals(id));
    }
    private void peers(int count) {
        var all=new ArrayList<TextVariantService.Candidate>();var own=add(id,"ORIGINAL_SOURCE");all.add(own);
        for(int i=0;i<count;i++) {
            UUID peerId=UUID.randomUUID();var peer=add(peerId,"ORIGINAL_SOURCE");all.add(peer);
            when(groups.findById(peerId)).thenReturn(Optional.of(CollectionGroup.builder().versionTraits(Map.of()).build()));
            when(variants.compare(id,new TextVariantService.Request(own.fileId(),peer.fileId()))).thenReturn(new TextVariantService.Comparison("token",own,peer,TextVariantComparison.compare("a","same","b","same")));
        }
        when(variants.candidates(id)).thenReturn(all);
    }
    @Test void fragmentsAreNotAnalyzedAsCompetingCopies() {
        group.setVersionTraits(Map.of("fragment",Map.of("ordinal",1)));assertThat(service.analyze(id)).isTrue();verifyNoInteractions(variants);
        assertThat(((Map<?,?>)group.getVersionTraits().get("textComparison")).get("state")).isEqualTo("SKIPPED_FRAGMENT");
    }
    @Test void boundedPortableReportDoesNotChangeReadingSelection() {
        peers(10);assertThat(service.analyze(id)).isTrue();
        var report=(Map<?,?>)group.getVersionTraits().get("textComparison");assertThat(report.get("state")).isEqualTo("READY");assertThat(report.get("omittedCandidateCount")).isEqualTo(2);
        assertThat((List<?>)report.get("items")).hasSize(8);assertThat(report.toString()).doesNotContain("/old/device",id.toString());
        assertThat(group.getVersionTraits()).doesNotContainKey("preferredReadingFileId");verify(variants,times(8)).compare(eq(id),any());
    }
    @Test void analysisNeverOverwritesANewerManualRevision() {
        peers(1);stale.set(true);assertThat(service.analyze(id)).isFalse();verify(groups,never()).saveAndFlush(any());verifyNoInteractions(metadata);assertThat(group.getVersionTraits()).isEmpty();
    }
    @Test void optionalReadFailureRetainsExplicitFailedReportAndWarns() {
        peers(1);when(variants.compare(eq(id),any())).thenThrow(new IllegalStateException("sensitive path"));assertThat(service.analyze(id)).isFalse();
        assertThat(((Map<?,?>)group.getVersionTraits().get("textComparison")).get("state")).isEqualTo("FAILED");
        assertThat(group.getVersionTraits().toString()).doesNotContain("sensitive path");verify(metadata).syncManifest(id);
    }
    @Test void noPeersStillRecordsThatAnalysisRan() {
        peers(0);assertThat(service.analyze(id)).isTrue();assertThat(((Map<?,?>)group.getVersionTraits().get("textComparison")).get("state")).isEqualTo("NO_COMPARABLE");
    }
    @Test void unchangedSyncedReportDoesNotCreateARevisionOrWriteTheCloudAgain() {
        peers(0);
        assertThat(service.analyze(id)).isTrue();
        group.setSyncState("SYNCED");
        assertThat(service.analyze(id)).isTrue();
        assertThat(group.getMetadataRevision()).isEqualTo(5);
        verify(groups).saveAndFlush(group);
        verify(metadata).syncManifest(id);
    }
    @Test void unchangedPendingReportRetriesTheSameRevision() {
        peers(0);
        when(metadata.syncManifest(id)).thenReturn(Map.of("syncState", "PENDING_SYNC"), Map.of("syncState", "SYNCED"));
        assertThat(service.analyze(id)).isFalse();
        assertThat(service.analyze(id)).isTrue();
        assertThat(group.getMetadataRevision()).isEqualTo(5);
        verify(groups).saveAndFlush(group);
        verify(metadata, times(2)).syncManifest(id);
    }
    @Test void firstComparisonOnAnAlreadySyncedGroupWritesOnlyItsManifestRevision() {
        group.setSyncState("SYNCED");
        peers(0);
        when(metadata.syncTextComparisonManifest(id, 5)).thenReturn(Map.of("syncState", "SYNCED"));
        assertThat(service.analyze(id)).isTrue();
        assertThat(group.getMetadataRevision()).isEqualTo(5);
        verify(metadata).syncTextComparisonManifest(id, 5);
        verify(metadata, never()).syncManifest(any());
    }
}
