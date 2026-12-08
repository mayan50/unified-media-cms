package com.unifiedmedia.cms.content;

import com.unifiedmedia.cms.pipeline.core.*;
import org.junit.jupiter.api.Test;
import java.util.*;
import static org.assertj.core.api.Assertions.*;

class BookCoverQualityTest {
    private static MediaArtifactCandidate cover(String id,int width,int height,double score,boolean measured) {
        return new MediaArtifactCandidate(id,MediaCategory.IMAGE,MediaFormat.PNG,AssetRoleRef.standard(AssetRole.COVER),AssetSlots.COVER,
                "source",null,MediaSourceReference.parse("sandbox://covers/"+id+".png"),score,List.of(),null,id+".png",null,
                Map.of("width",width,"height",height,"bookCoverMeasured",measured),false,null);
    }
    private final AssetDecisionEngine.AssetSelectionPolicy policy=AssetDecisionEngine.AssetSelectionPolicy.defaults();
    @Test void readablePortraitWinsOverSlightlyMoreIdealLowResolution() {
        var tiny=cover("tiny",200,300,.9,true); var large=cover("large",1200,1700,.9,true);
        assertThat(BookCoverQuality.prefer(List.of(tiny,large),policy,false)).containsExactly(large);
    }
    @Test void manualChoiceIsNeverReplaced() {
        var list=List.of(cover("tiny",200,300,.9,true),cover("large",1200,1700,.9,true));
        assertThat(BookCoverQuality.prefer(list,policy,true)).containsExactlyElementsOf(list);
    }
    @Test void lowConfidenceAndUnmeasuredClaimsDoNotBecomeAutomaticChoices() {
        var list=List.of(cover("tiny",200,300,.9,true),cover("untrusted",4000,6000,.2,true),cover("claimed",5000,7500,.9,false));
        assertThat(BookCoverQuality.prefer(list,policy,false)).containsExactlyElementsOf(list);
        var disabled=new AssetDecisionEngine.AssetSelectionPolicy(.6,.2,AssetDecisionEngine.MissingPolicy.SKIP,
                AssetDecisionEngine.InvalidCandidatePolicy.DISCARD,Map.of("source",0.0));
        assertThat(BookCoverQuality.prefer(list,disabled,false)).containsExactlyElementsOf(list);
    }
    @Test void resolutionNotFileSizeOrArrivalOrderDeterminesWinnerWithinReasonableRatio() {
        var a=cover("a",800,1200,.9,true);var b=cover("b",1400,2200,.9,true);
        assertThat(BookCoverQuality.prefer(List.of(a,b),policy,false)).containsExactly(b);
        assertThat(BookCoverQuality.prefer(List.of(b,a),policy,false)).containsExactly(b);
    }
}
