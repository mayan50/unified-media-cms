package com.unifiedmedia.cms.pipeline.nodes.scraper.douban;

import com.unifiedmedia.cms.pipeline.payload.ScrapeCandidate;
import org.junit.jupiter.api.Test;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;

class DoubanBookLookupTest {
    private ScrapeCandidate candidate(String id, String title, String isbn) {
        return new ScrapeCandidate("douban", id, title, null, null, List.of("作者"), List.of(),
                isbn == null ? Map.of() : Map.of("isbn", isbn));
    }
    @Test void emptySearchDoesNotFetchDetails() {
        var lookup = new DoubanBookLookup(query -> List.of(), value -> { throw new AssertionError(); });
        assertEquals(DoubanBookLookup.Status.NOT_FOUND, lookup.lookup("作品", null, null, null).status());
    }
    @Test void unrelatedSingleCandidateIsNotAdopted() {
        var lookup = new DoubanBookLookup(query -> List.of(candidate("1", "另一本书", null)), value -> { throw new AssertionError(); });
        assertEquals(DoubanBookLookup.Status.NEEDS_SELECTION, lookup.lookup("作品", null, null, null).status());
    }
    @Test void isbnSelectsEditionInsteadOfFirstSameTitle() {
        var right = candidate("2", "作品", "750636543X");
        var lookup = new DoubanBookLookup(query -> {
            assertEquals("9787506365437", query);
            return List.of(candidate("1", "作品", null), right);
        }, value -> value);
        var result = lookup.lookup("作品", "作者", "750636543X", null);
        assertEquals(DoubanBookLookup.Status.FOUND, result.status());
        assertSame(right, result.detail());
    }
    @Test void emptyIsbnDiscoveryUsesTitleButStillRequiresOneExactEdition() {
        var queries=new ArrayList<String>();
        var right=candidate("2","从一到无穷大","9787201151304");
        var lookup=new DoubanBookLookup(query->{
            queries.add(query);
            return query.equals("9787201151304")?List.of():List.of(candidate("1","从一到无穷大","9787100165709"),right);
        },value->value);
        var result=lookup.lookup("从一到无穷大","乔治·伽莫夫","9787201151304",null);
        assertEquals(DoubanBookLookup.Status.FOUND,result.status());
        assertSame(right,result.detail());
        assertEquals(List.of("9787201151304","从一到无穷大"),queries);
    }
    @Test void titleFallbackDoesNotAdoptWrongEditionOrRepeatAnIsbnAsTitle() {
        var calls=new ArrayList<String>();
        var lookup=new DoubanBookLookup(query->{
            calls.add(query);
            return query.equals("9787201151304")?List.of():List.of(candidate("1","从一到无穷大","9787100165709"));
        },value->value);
        assertEquals(DoubanBookLookup.Status.NEEDS_SELECTION,lookup.lookup("从一到无穷大",null,"9787201151304",null).status());
        calls.clear();
        assertEquals(DoubanBookLookup.Status.NOT_FOUND,lookup.lookup("9787201151304",null,"9787201151304",null).status());
        assertEquals(List.of("9787201151304"),calls);
    }
    @Test void explicitIdSkipsSearchButStillChecksKnownIsbn() {
        var lookup = new DoubanBookLookup(query -> { throw new AssertionError(); }, value -> candidate(value.externalId(), "作品", null));
        assertEquals(DoubanBookLookup.Status.NEEDS_SELECTION, lookup.lookup("作品", null, "750636543X", "42").status());
        assertEquals(DoubanBookLookup.Status.FOUND, lookup.lookup("作品", null, null, "42").status());
    }
    @Test void fetchedVolumeDoesNotInheritWholeWorkSearchIdentity() {
        var lookup = new DoubanBookLookup(query -> List.of(candidate("1", "作品名称", null)),
                value -> candidate("1", "作品名称（卷一）", null));
        assertEquals(DoubanBookLookup.Status.NEEDS_SELECTION, lookup.lookup("作品名称", "作者", null, null).status());
        // An explicitly selected source ID is a user's choice, not an automatic match.
        assertEquals(DoubanBookLookup.Status.FOUND, lookup.lookup("作品名称", "作者", null, "1").status());
    }
    @Test void failureIsNotReportedAsEmptyResult() {
        var lookup = new DoubanBookLookup(query -> { throw new IllegalStateException("fixture"); }, value -> value);
        assertThrows(IllegalStateException.class, () -> lookup.lookup("作品", null, null, null));
    }
    @Test void needsSelectionCarriesExternalIdAuthorsAndEditionEvidence() {
        var ed1 = new ScrapeCandidate("douban", "10546125", "荆棘之城", "文景版简介", null,
                List.of("萨拉·沃特斯"), List.of("悬疑"),
                Map.of("isbn", "9787208106215", "publisher", "上海人民出版社", "publishedDate", "2012-05", "pages", "620"));
        var ed2 = new ScrapeCandidate("douban", "27098112", "荆棘之城", "译林版简介", null,
                List.of("萨拉·沃特斯"), List.of("悬疑"),
                Map.of("isbn", "9787544771234", "publisher", "译林出版社", "publishedDate", "2018-09", "pages", "640"));
        var lookup = new DoubanBookLookup(query -> List.of(ed1, ed2), value -> value);
        var result = lookup.lookup("荆棘之城", "萨拉·沃特斯", null, null);
        assertEquals(DoubanBookLookup.Status.NEEDS_SELECTION, result.status());
        assertNotNull(result.selection());
        assertEquals(2, result.selection().candidates().size());
        var first = result.selection().candidates().get(0);
        assertEquals("douban", first.source());
        assertEquals("10546125", first.externalId());
        assertEquals("9787208106215", first.isbn());
        assertEquals("上海人民出版社", first.publisher());
        assertEquals("2012-05", first.publishedDate());
        assertEquals(620, first.pages());
        assertTrue(first.isAdoptable());
    }
}
