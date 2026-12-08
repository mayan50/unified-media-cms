package com.unifiedmedia.cms.pipeline.core;

import org.junit.jupiter.api.Test;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;

class BookTaxonomyTest {
    @Test void libraryAcronymsRemainValidAndRelatedConceptsStaySeparate() {
        var vocabulary=new BookMetadataVocabulary(List.of("GL"), List.of("BL"));
        assertEquals(List.of("GL", "双女主", "女同", "科幻", "幻想未来"), vocabulary.preferExisting("categories",
                List.of("Girls’ Love", "百合", "双女主", "女同", "科幻", "幻想未来")));
        assertEquals(List.of("BL", "男孕", "触手"), vocabulary.preferExisting("tags",List.of("Boys' Love", "男孕", "触手")));
        assertEquals(List.of("女同性恋爱", "女性同性恋题材"), BookTaxonomy.normalize(List.of("女同性恋爱", "女性同性恋题材"),List.of(),false));
        assertEquals(List.of("百合"), BookTaxonomy.normalize(List.of("女同性恋爱", "女性同性恋题材"),List.of(),true));
    }
    @Test void rawSpellingFieldAndSourceSurviveNormalizationAndRepeatedPasses() {
        var patch=new EnrichmentResult("jjwxc",Map.of("categories",FieldValue.of(List.of("女同性恋爱", "Girls’ Love"),Confidence.HIGH,"https://example.org/book"),
                "tags",FieldValue.of(List.of("青梅竹马", "双女主"),Confidence.HIGH)));
        var result=BookTaxonomy.normalize(patch,BookMetadataVocabulary.EMPTY);
        assertEquals(List.of("百合"),result.fields().get("categories").value());
        var sources=BookTaxonomy.observations(result.fields().get(BookTaxonomy.SOURCES).value());
        assertEquals(2,sources.size());
        assertEquals(List.of("女同性恋爱", "Girls’ Love"),sources.get(0).terms());
        assertEquals("jjwxc",sources.get(0).source());
        assertEquals("https://example.org/book",sources.get(0).url());
        assertEquals(sources,BookTaxonomy.observations(BookTaxonomy.normalize(result,BookMetadataVocabulary.EMPTY).fields().get(BookTaxonomy.SOURCES).value()));
    }
    @Test void historicalEnglishSpellingNeverBiasesNewAdoptionWhenLibraryOnlyHasThatSpelling() {
        // 2026-11-04 audit reproduction: the only library category/tag spelling is the
        // historical auto-produced English form. New results must fall back to the
        // canonical name instead of perpetuating the legacy spelling.
        var legacyOnlyCategories=new BookMetadataVocabulary(List.of("Girls' Love"),List.of("Boys' Love"));
        assertEquals(List.of("百合"),legacyOnlyCategories.preferExisting("categories",List.of("GL")));
        assertEquals(List.of("百合"),legacyOnlyCategories.preferExisting("categories",List.of("百合")));
        assertEquals(List.of("百合"),legacyOnlyCategories.preferExisting("categories",List.of("Girls' Love")));
        assertEquals(List.of("百合"),BookTaxonomy.normalize(List.of("Girls’ Love"),List.of("Girls’ Love"),false));
        assertEquals(List.of("百合","耽美"),BookTaxonomy.normalize(
                List.of("Girls' Love","Boys’ Love"),List.of("Girls' Love","Boys’ Love"),false));
        var legacyOnlyTags=new BookMetadataVocabulary(List.of(),List.of("Boys' Love"));
        assertEquals(List.of("耽美"),legacyOnlyTags.preferExisting("tags",List.of("BL")));
        assertEquals(List.of("耽美"),legacyOnlyTags.preferExisting("tags",List.of("Boys' Love")));
    }
    @Test void userChosenLibraryDisplaysGLAndBLRemainPreferredAndSynonymsCollapse() {
        assertEquals(List.of("GL"),new BookMetadataVocabulary(List.of("GL"),List.of())
                .preferExisting("categories",List.of("Girls' Love","百合","GL","Girls’ Love")));
        assertEquals(List.of("BL"),new BookMetadataVocabulary(List.of(),List.of("BL"))
                .preferExisting("tags",List.of("Boys’ Love","耽美","Boys' Love")));
        assertEquals(List.of("百合"),new BookMetadataVocabulary(List.of("百合"),List.of())
                .preferExisting("categories",List.of("Girls' Love","GL","百合")));
    }
    @Test void legacyEnglishFormsRemainSearchEquivalentsButCanonicalWinsWithoutLibraryChoice() {
        var glKeys=BookTaxonomy.equivalents("百合",false).stream().map(BookTaxonomy::key).toList();
        assertTrue(glKeys.contains(BookTaxonomy.key("Girls' Love")));
        assertTrue(glKeys.contains(BookTaxonomy.key("Girls’ Love")));
        assertTrue(glKeys.contains(BookTaxonomy.key("GL")));
        var blKeys=BookTaxonomy.equivalents("BL",false).stream().map(BookTaxonomy::key).toList();
        assertTrue(blKeys.contains(BookTaxonomy.key("Boys' Love")));
        assertTrue(blKeys.contains(BookTaxonomy.key("耽美")));
        assertEquals(List.of("百合","耽美"),BookTaxonomy.normalize(List.of("Girls’ Love","Boys’ Love"),List.of(),false));
    }
    @Test void foreignTermsWithoutConfirmedMappingAreNeverGuessedOrCollapsed() {
        // Vietnamese categories observed on historical works stay as source terms:
        // no guessed Chinese translation and no collapsing onto the 百合 synonym group.
        var vocabulary=new BookMetadataVocabulary(List.of("Girls' Love","百合"),List.of("Girls' Love"));
        assertEquals(List.of("Bách hợp","đoản văn","hiện đại","đô thị tình duyên"),
                vocabulary.preferExisting("categories",List.of("Bách hợp","đoản văn","hiện đại","đô thị tình duyên")));
        assertEquals(List.of("Bách hợp"),BookTaxonomy.normalize(List.of("Bách hợp"),List.of("百合"),false));
        assertEquals(List.of("百合","Bách hợp"),
                vocabulary.preferExisting("categories",List.of("Girls' Love","Bách hợp")));
    }
    @Test void sourceObservationsKeepRawLegacySpellingWhileAdoptionUsesCanonical() {
        var vocabulary=new BookMetadataVocabulary(List.of("Girls' Love"),List.of());
        var result=BookTaxonomy.normalize(new EnrichmentResult("book-content-analysis",
                Map.of("categories",FieldValue.of(List.of("Girls' Love"),Confidence.MEDIUM))),vocabulary);
        assertEquals(List.of("百合"),result.fields().get("categories").value());
        var observations=BookTaxonomy.observations(result.fields().get(BookTaxonomy.SOURCES).value());
        assertEquals(List.of("Girls' Love"),observations.get(0).terms());
        assertEquals("book-content-analysis",observations.get(0).source());
    }
    @Test void lockedTermsAreNotRewrittenAndSuggestionsAreNotAWhitelist() {
        var result=BookTaxonomy.normalize(new EnrichmentResult("manual",Map.of("tags",new FieldValue(List.of("Girls’ Love"),Confidence.HIGH,null,true))),BookMetadataVocabulary.EMPTY);
        assertEquals(List.of("Girls’ Love"),result.fields().get("tags").value());
        assertEquals(List.of("我的新题材"),BookTaxonomy.normalize(List.of(" 我的新题材 "),List.of(),false));
        assertTrue(BookTaxonomy.suggestions("categories").containsAll(List.of("科普", "教材", "社会学", "百合")));
        assertTrue(BookTaxonomy.suggestions("tags").containsAll(List.of("单片机", "科学史", "青梅竹马")));
        assertEquals(BookTaxonomy.suggestions("tags").size(),new HashSet<>(BookTaxonomy.suggestions("tags")).size());
    }
}
