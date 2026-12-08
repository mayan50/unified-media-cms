package com.unifiedmedia.cms.product;

import com.unifiedmedia.cms.pipeline.core.*;
import org.junit.jupiter.api.Test;
import java.util.*;
import static org.assertj.core.api.Assertions.*;

class ConfirmedFragmentsTest {
    final UUID node=UUID.randomUUID();
    final List<VfsFile> sources=List.of(source("/input/book-one.txt"),source("/input/book-three.txt"));
    VfsFile source(String path){return VfsFile.builder().remotePath(path).format(MediaFormat.TXT).fileName(path.substring(path.lastIndexOf('/')+1)).build();}
    ConfirmedFragments.File file(String path,int ordinal){return new ConfirmedFragments.File(path,"a".repeat(64),ordinal,"PART");}
    ConfirmedFragments.Group group(List<ConfirmedFragments.File> files){return new ConfirmedFragments.Group("not-an-authority","Confirmed work",files);}
    @Test void declarationKeepsRealOrdinalNotDownloadOrderAndBindsSourceHash() {
        var result=ConfirmedFragments.freeze(node,List.of(group(List.of(file(sources.get(1).getRemotePath(),3),file(sources.get(0).getRemotePath(),1)))),sources);
        assertThat(result).extracting(ConfirmedFragments.Part::ordinal).containsExactly(3,1);
        assertThat(result.get(0).expectedOrdinals()).containsExactly(1,3);assertThat(result.get(0).sha256()).isEqualTo("a".repeat(64));
        assertThat(result).extracting(ConfirmedFragments.Part::cohort).containsOnly(result.get(0).cohort());
    }
    @Test void arbitraryOutsideFileCannotBecomeConfirmedInput() {
        assertThatThrownBy(()->ConfirmedFragments.freeze(node,List.of(group(List.of(file("/other/book.txt",1),file(sources.get(0).getRemotePath(),2)))),sources)).hasMessageContaining("本次");
    }
    @Test void duplicateOrdinalRequiresUserResolution() {
        assertThatThrownBy(()->ConfirmedFragments.freeze(node,List.of(group(List.of(file(sources.get(0).getRemotePath(),1),file(sources.get(1).getRemotePath(),1)))),sources)).hasMessageContaining("序号");
    }
    @Test void oneFileCannotBeAssignedToTwoDeclaredWorks() {
        var g=group(List.of(file(sources.get(0).getRemotePath(),1),file(sources.get(1).getRemotePath(),2)));
        assertThatThrownBy(()->ConfirmedFragments.freeze(node,List.of(g,g),sources)).hasMessageContaining("重复");
    }
    @Test void separateNodeNeverUsesAnotherNodesCohort() {
        var g=group(List.of(file(sources.get(0).getRemotePath(),1),file(sources.get(1).getRemotePath(),2)));
        assertThat(ConfirmedFragments.freeze(node,List.of(g),sources).get(0).cohort()).isNotEqualTo(ConfirmedFragments.freeze(UUID.randomUUID(),List.of(g),sources).get(0).cohort());
    }
    @Test void oldFrozenPlanDoesNotEnableNewAnalysis() throws Exception {
        var analysis=new com.fasterxml.jackson.databind.ObjectMapper().readValue("{}",BookRunConfiguration.Analysis.class);
        assertThat(analysis.recognizeFragments()).isFalse();assertThat(analysis.compareTexts()).isFalse();assertThat(analysis.fragments()).isEmpty();
    }
}
