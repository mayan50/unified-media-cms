package com.unifiedmedia.cms.library.text;

import org.junit.jupiter.api.Test;
import java.util.*;
import static org.assertj.core.api.Assertions.*;

class TextAssemblySelectionTest {
    private static final String SHA="a".repeat(64);
    private static Map<String,Object> traits(){return Map.of("preferredReadingFileId",UUID.randomUUID().toString(),"quality","原样",
            "textAssembly",Map.of("outputRelativePath",".umc/derived/new.txt","sha256",SHA));}
    @Test void explicitVariantChoiceWinsOverOlderAssemblyWhenRebuilding() {
        var values=new HashMap<>(traits());
        values.put("readingSelection",Map.of("rootRelativePath","original.txt","sha256",SHA));
        UUID chosen=UUID.randomUUID();
        var result=TextAssemblySelection.remap(values,List.of(new TextAssemblySelection.Candidate(chosen,"original.txt",SHA),
                new TextAssemblySelection.Candidate(UUID.randomUUID(),".umc/derived/new.txt",SHA)));
        assertThat(result.issue()).isNull();
        assertThat(result.traits()).containsEntry("preferredReadingFileId",chosen.toString());
    }
    @Test void missingExplicitChoiceDoesNotSilentlyFallBackToAnOldAssembly() {
        var values=new HashMap<>(traits());
        values.put("readingSelection",Map.of("rootRelativePath","missing.txt","sha256",SHA));
        var result=TextAssemblySelection.remap(values,List.of(new TextAssemblySelection.Candidate(UUID.randomUUID(),".umc/derived/new.txt",SHA)));
        assertThat(result.issue()).isNotNull();
        assertThat(result.traits()).doesNotContainKey("preferredReadingFileId");
    }
    @Test void mapsToCurrentDatabaseFileByRelativePathAndHash() {
        UUID local=UUID.randomUUID();var original=traits();
        var result=TextAssemblySelection.remap(original,List.of(new TextAssemblySelection.Candidate(local,".umc/derived/new.txt",SHA)));
        assertThat(result.issue()).isNull();assertThat(result.traits()).containsEntry("preferredReadingFileId",local.toString()).containsEntry("quality","原样");
        assertThat(original.get("preferredReadingFileId")).isNotEqualTo(local.toString());
    }
    @Test void matchingHashAtDifferentPathIsNotTheClaimedOutput() {
        var result=TextAssemblySelection.remap(traits(),List.of(new TextAssemblySelection.Candidate(UUID.randomUUID(),"other.txt",SHA)));
        assertThat(result.issue()).contains("未找到");assertThat(result.traits()).doesNotContainKey("preferredReadingFileId");
    }
    @Test void samePathWithChangedBytesIsNotSelected() {
        var result=TextAssemblySelection.remap(traits(),List.of(new TextAssemblySelection.Candidate(UUID.randomUUID(),".umc/derived/new.txt","b".repeat(64))));
        assertThat(result.issue()).isNotNull();assertThat(result.traits()).doesNotContainKey("preferredReadingFileId");
    }
    @Test void ambiguousMatchesAreExplicitNotEnumerationDependent() {
        var result=TextAssemblySelection.remap(traits(),List.of(new TextAssemblySelection.Candidate(UUID.randomUUID(),".umc/derived/new.txt",SHA),new TextAssemblySelection.Candidate(UUID.randomUUID(),".umc/derived/new.txt",SHA)));
        assertThat(result.issue()).contains("多个");assertThat(result.traits()).containsKey("textAssemblySelectionIssue").doesNotContainKey("preferredReadingFileId");
    }
    @Test void retriesUnchangedFailureAfterMissingOutputIsSupplied() {
        var failed = new HashMap<>(TextAssemblySelection.remap(traits(),List.of()).traits());
        failed.put("textAssemblySelectionRevision",3);
        assertThat(TextAssemblySelection.shouldRemap(true,failed,3,3)).isTrue();
        UUID current=UUID.randomUUID();
        var fixed=TextAssemblySelection.remap(failed,List.of(new TextAssemblySelection.Candidate(current,".umc/derived/new.txt",SHA)));
        assertThat(fixed.traits()).containsEntry("preferredReadingFileId",current.toString()).doesNotContainKey("textAssemblySelectionIssue");
    }
    @Test void aNewerManualRevisionOrPreferenceCannotBeRemappedByOldManifest() {
        var failed=new HashMap<String,Object>();failed.put("textAssemblySelectionIssue","missing");failed.put("textAssemblySelectionRevision",3);
        assertThat(TextAssemblySelection.shouldRemap(true,failed,4,3)).isFalse();
        failed.put("preferredReadingFileId",UUID.randomUUID().toString());
        assertThat(TextAssemblySelection.shouldRemap(true,failed,3,3)).isFalse();
    }
    @Test void existingHealthyGroupKeepsItsChoiceAndNewGroupIgnoresOldUuid() {
        assertThat(TextAssemblySelection.shouldRemap(true,traits(),3,3)).isFalse();
        assertThat(TextAssemblySelection.shouldRemap(false,traits(),3,3)).isTrue();
    }
    @Test void oldForeignUuidWithoutPortableClaimIsNeverTrusted() {
        var result=TextAssemblySelection.remap(Map.of("preferredReadingFileId",UUID.randomUUID().toString(),"quality","保留"),List.of());
        assertThat(result.traits()).containsEntry("quality","保留").doesNotContainKey("preferredReadingFileId");
    }
    @Test void portableExportRetainsPathAndHashButOmitsLocalSelectionIdentity() {
        var portable=TextAssemblySelection.portableTraits(traits());
        assertThat(portable).containsKey("textAssembly").doesNotContainKey("preferredReadingFileId");
        UUID id=UUID.randomUUID();
        assertThat(TextAssemblySelection.remap(portable,List.of(new TextAssemblySelection.Candidate(id,".umc/derived/new.txt",SHA))).traits())
                .containsEntry("preferredReadingFileId",id.toString());
    }

}
