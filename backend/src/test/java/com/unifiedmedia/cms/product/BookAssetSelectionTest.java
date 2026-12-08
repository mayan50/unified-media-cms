package com.unifiedmedia.cms.product;

import com.unifiedmedia.cms.pipeline.core.*;
import com.unifiedmedia.cms.pipeline.payload.ResolvedMetadata;
import org.junit.jupiter.api.Test;
import java.util.*;
import static org.assertj.core.api.Assertions.*;

class BookAssetSelectionTest {
    MediaArtifactCandidate cover(String id){
        return new MediaArtifactCandidate(id,MediaCategory.IMAGE,MediaFormat.JPG,AssetRoleRef.standard(AssetRole.COVER),
                AssetSlots.COVER,"catalog","record",MediaSourceReference.parse("https://example.test/"+id+".jpg"),
                .9,List.of(),null,id+".jpg",null,Map.of(),false,null);
    }
    BookAssetSelection.Input input(boolean locked,boolean coverLocked,Map<String,ManualLocks.Lock> choices){
        return new BookAssetSelection.Input(UUID.randomUUID(),UUID.randomUUID(),UUID.randomUUID(),null,
                ResolvedMetadata.of(Map.of()),List.of(cover("a"),cover("b")),AssetSlots.defaultSlots(),Map.of(),choices,
                null,locked,coverLocked,null);
    }
    @Test void ambiguityReturnsPendingInsteadOfSuccessfulManifest(){
        var input=input(false,false,Map.of());var result=BookAssetSelection.select(input);
        assertThat(result.status()).isEqualTo(AssetAssemblyOutcome.AssemblyStatus.PENDING_ARBITRATION);
        assertThat(result.manifest()).isNull();assertThat(result.batch()).isNotNull();
        assertThat(BookAssetSelection.select(input)).isEqualTo(result);
    }
    @Test void automaticCoversRespectBothLocks(){
        for(var input:List.of(input(true,false,Map.of()),input(false,true,Map.of()))){
            var result=BookAssetSelection.select(input);
            assertThat(result.status()).isEqualTo(AssetAssemblyOutcome.AssemblyStatus.RESOLVED);
            assertThat(result.manifest().entries()).isEmpty();
        }
    }
    @Test void manualChoiceSurvivesLocksAndHasExplicitReason(){
        var input=input(true,true,Map.of(AssetSlots.COVER,new ManualLocks.CandidateLock(AssetSlots.COVER,List.of("b"))));
        var result=BookAssetSelection.select(input);
        assertThat(result.manifest().entries()).singleElement().satisfies(entry->{
            assertThat(entry.candidateIds()).containsExactly("b");
            assertThat(entry.selectionReason()).isEqualTo(ResolvedAssetEntry.SelectionReason.MANUAL_LOCK);
        });
    }
    @Test void missingExecutionIdentityIsRejected(){
        assertThatThrownBy(()->new BookAssetSelection.Input(null,UUID.randomUUID(),null,null,ResolvedMetadata.of(Map.of()),
                List.of(),AssetSlots.defaultSlots(),Map.of(),Map.of(),null,false,false,null)).isInstanceOf(NullPointerException.class);
    }
    @Test void lockedAutomationDoesNotHideUnknownSlot() {
        var base=input(true,false,Map.of());
        var input=new BookAssetSelection.Input(base.runId(),base.taskId(),base.assetId(),null,base.metadata(),
                base.candidates(),Map.of(AssetSlots.CONVERTED_BOOK,AssetSlots.defaultSlots().get(AssetSlots.CONVERTED_BOOK)),
                Map.of(),Map.of(),null,true,false,null);
        assertThatThrownBy(()->BookAssetSelection.select(input)).isInstanceOf(AssetDecisionEngine.AssetDecisionInputException.class);
    }
    @Test void primaryArtifactIsNotSuppressedByAttachmentLocks() {
        var base=input(true,true,Map.of());
        var input=new BookAssetSelection.Input(base.runId(),base.taskId(),base.assetId(),null,base.metadata(),
                List.of(cover("primary")),base.slots(),Map.of(),Map.of(),AssetSlots.COVER,true,true,null);
        assertThat(BookAssetSelection.select(input).manifest().entries()).singleElement()
                .satisfies(entry->assertThat(entry.mainArtifact()).isTrue());
    }
    @Test void measuredQualityChoosesLargeImageButNeverOverridesManualChoice() {
        var base=input(false,false,Map.of());
        var candidates=List.of(measured("small",200,300),measured("large",1200,1700));
        for(boolean manual:List.of(false,true)) {
            var choices=manual?Map.<String,ManualLocks.Lock>of(AssetSlots.COVER,
                    new ManualLocks.CandidateLock(AssetSlots.COVER,List.of("small"))):Map.<String,ManualLocks.Lock>of();
            var input=new BookAssetSelection.Input(base.runId(),base.taskId(),base.assetId(),UUID.randomUUID(),
                    base.metadata(),candidates,base.slots(),Map.of(),choices,null,false,false,null);
            assertThat(BookAssetSelection.select(input).manifest().entries()).singleElement()
                    .satisfies(entry->assertThat(entry.candidateIds()).containsExactly(manual?"small":"large"));
        }
    }
    MediaArtifactCandidate measured(String id,int width,int height) {
        var c=cover(id);
        return new MediaArtifactCandidate(c.candidateId(),c.mediaCategory(),c.mediaFormat(),c.role(),c.slot(),c.source(),c.sourceRecordId(),
                c.sourceReference(),c.confidenceScore(),c.evidence(),c.contentHash(),c.logicalName(),c.order(),
                Map.of("bookCoverMeasured",true,"width",width,"height",height),false,null);
    }
}
