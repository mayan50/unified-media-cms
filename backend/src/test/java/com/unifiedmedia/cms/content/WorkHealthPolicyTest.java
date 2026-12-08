package com.unifiedmedia.cms.content;

import org.junit.jupiter.api.Test;
import java.util.List;
import static org.assertj.core.api.Assertions.*;

class WorkHealthPolicyTest {
    @Test void oneWorkingEditionIsEnough(){assertThat(WorkHealthPolicy.book(List.of("MISSING","AVAILABLE"),"AVAILABLE",true,true,false).state()).isEqualTo("NORMAL");}
    @Test void coverLossNeverJustifiesDeletingWork(){var result=WorkHealthPolicy.book(List.of("AVAILABLE"),"MISSING",true,true,false);assertThat(result.state()).isEqualTo("INCOMPLETE");assertThat(result.cleanupEligible()).isFalse();}
    @Test void unknownAndOfflineAreNotMissing(){for(var state:List.of("UNKNOWN","UNAVAILABLE")){var result=WorkHealthPolicy.book(List.of("MISSING",state),"MISSING",true,true,false);assertThat(result.state()).isEqualTo("UNCONFIRMED");assertThat(result.cleanupEligible()).isFalse();}}
    @Test void onlyExhaustedCoreFailureIsCleanupCandidate(){assertThat(WorkHealthPolicy.book(List.of("MISSING"),"AVAILABLE",true,false,false).cleanupEligible()).isFalse();assertThat(WorkHealthPolicy.book(List.of("MISSING"),"AVAILABLE",true,true,false).cleanupEligible()).isTrue();assertThat(WorkHealthPolicy.book(List.of("MISSING"),"AVAILABLE",true,true,true).cleanupEligible()).isFalse();}
    @Test void metadataDoesNotMakeCoreUnusable(){assertThat(WorkHealthPolicy.book(List.of("AVAILABLE"),"AVAILABLE",false,true,false).state()).isEqualTo("INCOMPLETE");}
}
