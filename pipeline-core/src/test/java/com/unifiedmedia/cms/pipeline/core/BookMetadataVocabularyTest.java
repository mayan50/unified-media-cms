package com.unifiedmedia.cms.pipeline.core;

import org.junit.jupiter.api.Test;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;

class BookMetadataVocabularyTest {
    final BookMetadataVocabulary vocabulary=new BookMetadataVocabulary(List.of("都市情感"),List.of("百合","职场","AI"));
    @Test void existingNamesAndChineseGenreAliasesAreReusedWithoutClosingVocabulary() {
        assertEquals(List.of("百合","AI","职场","日久生情"),vocabulary.preferExisting("tags",
                List.of("Girls’ Love","GL","百合","ａｉ","职场","日久生情")));
        assertEquals(List.of("都市情感","新分类"),vocabulary.preferExisting("categories",List.of(" 都市情感 ","新分类")));
    }
    @Test void supplementCanonicalizesNewTermsButNeverReplacesManualOrLockedTags() {
        var patch=new EnrichmentResult("analysis",Map.of("tags",FieldValue.of(List.of("Girls' Love","职场"),Confidence.MEDIUM)));
        assertEquals(List.of("百合","职场"),new OrganizerMetadataView(Map.of(),Set.of(),false,vocabulary).accept(patch,"analysis").fields().get("tags").value());
        assertTrue(new OrganizerMetadataView(Map.of("tags",List.of("人工标签")),Set.of(),false,vocabulary).accept(patch,"analysis").fields().isEmpty());
        assertTrue(new OrganizerMetadataView(Map.of(),Set.of("tags"),false,vocabulary).accept(patch,"analysis").fields().isEmpty());
    }
}
