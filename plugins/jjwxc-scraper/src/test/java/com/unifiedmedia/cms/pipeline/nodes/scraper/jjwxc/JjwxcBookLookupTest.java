package com.unifiedmedia.cms.pipeline.nodes.scraper.jjwxc;

import com.unifiedmedia.cms.pipeline.payload.ScrapeCandidate;
import com.unifiedmedia.cms.pipeline.nodes.scraper.jjwxc.client.JjwxcDetailClient.DetailResult;
import com.unifiedmedia.cms.pipeline.nodes.scraper.jjwxc.parser.MergedDetail;
import org.junit.jupiter.api.Test;
import java.io.IOException;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;

class JjwxcBookLookupTest {
    @Test void publicationFieldsRemainStructuredWithoutDraftOrNode() {
        var candidate=new ScrapeCandidate("jjwxc","3676002","余生为期","简介内容","https://img.jjwxc.net/cover.jpg",List.of("闵然"),List.of("言情"),Map.of());
        var detail=new MergedDetail();detail.setOneLineSummary("余生为你，为期不远");
        detail.setGenre("原创-言情-近代现代-爱情");detail.setCompletionStatus("completed");
        detail.setWordCount(185107L);detail.setRating(9.6);detail.setPublishDate("2020-05-15");
        var fields=JjwxcMetadataMapper.fields(new DetailResult(candidate,detail));
        assertEquals("余生为期",fields.get("title").value());assertEquals("简介内容",fields.get("summary").value());
        assertEquals("余生为你，为期不远",fields.get("tagline").value());
        assertEquals("completed",fields.get("completionStatus").value());
        assertEquals(185107L,fields.get("wordCount").value());assertEquals("晋江文学城",fields.get("publisher").value());
        assertEquals(2020,fields.get("publishYear").value());
        assertTrue(fields.values().stream().noneMatch(com.unifiedmedia.cms.pipeline.core.FieldValue::locked));
    }
    private ScrapeCandidate candidate(String id,String title){return new ScrapeCandidate("jjwxc",id,title,null,null,List.of("作者"),List.of(),Map.of());}
    @Test void noResultsDoesNotFetchDetailOrClaimFound() throws Exception {
        var lookup=new JjwxcBookLookup((title,author)->List.of(),candidate->{throw new AssertionError("No detail fetch");});
        var result=lookup.lookup("作品","作者",null);
        assertEquals(JjwxcBookLookup.Status.NOT_FOUND,result.status());assertNull(result.detail());
    }
    @Test void unrelatedSingleResultRequiresSelection() throws Exception {
        var lookup=new JjwxcBookLookup((title,author)->List.of(candidate("1","另一本书")),candidate->{throw new AssertionError("No detail fetch");});
        var result=lookup.lookup("作品","作者",null);
        assertEquals(JjwxcBookLookup.Status.NEEDS_SELECTION,result.status());assertNotNull(result.selection());
    }
    @Test void transportFailureIsNotAnEmptySearch(){
        var lookup=new JjwxcBookLookup((title,author)->{throw new IOException("fixture");},candidate->{throw new AssertionError();});
        assertThrows(IOException.class,()->lookup.lookup("作品","作者",null));
    }
    @Test void explicitIdentitySkipsSearchAndPreservesPartialDetailStatus() throws Exception {
        var detail=new DetailResult(candidate("42","作品"),new MergedDetail(),false,List.of("部分资料不可用"));
        var lookup=new JjwxcBookLookup((title,author)->{throw new AssertionError("No second search");},candidate->{assertEquals("42",candidate.externalId());return detail;});
        var result=lookup.lookup(null,null,"42");
        assertEquals(JjwxcBookLookup.Status.FOUND,result.status());assertSame(detail,result.detail());assertFalse(result.detail().isComplete());
    }
    @Test void matchedResultMapsFieldsWithoutNodeContext() throws Exception {
        var detail = new DetailResult(candidate("42", "作品"), new MergedDetail(), true, List.of());
        var lookup = new JjwxcBookLookup((title, author) -> List.of(candidate("42", "作品")), found -> detail);
        var result = lookup.lookup("作品", "作者", null);
        assertEquals(JjwxcBookLookup.Status.FOUND, result.status());
        var fields = JjwxcMetadataMapper.fields(result.detail());
        assertTrue(fields.containsKey("title"));
        assertTrue(fields.containsKey("author"));
        assertTrue(fields.containsKey("externalIds"));
        assertFalse(fields.containsKey("rating"));
        assertThrows(UnsupportedOperationException.class, fields::clear);
    }
    @Test void needsSelectionCarriesExternalIdAndAuthors() throws Exception {
        var c1 = new ScrapeCandidate("jjwxc", "3676002", "余生为期", "简介1", null, List.of("闵然"), List.of("现代"), Map.of("completionStatus", "完结"));
        var c2 = new ScrapeCandidate("jjwxc", "9990001", "余生为期", "简介2", null, List.of("另一作者"), List.of(), Map.of());
        var lookup = new JjwxcBookLookup((title, author) -> List.of(c1, c2), candidate -> { throw new AssertionError(); });
        var result = lookup.lookup("余生为期", null, null);
        assertEquals(JjwxcBookLookup.Status.NEEDS_SELECTION, result.status());
        assertEquals(2, result.selection().candidates().size());
        assertEquals("3676002", result.selection().candidates().get(0).externalId());
        assertEquals(List.of("闵然"), result.selection().candidates().get(0).authors());
        assertTrue(result.selection().candidates().get(0).isAdoptable());
    }
}
