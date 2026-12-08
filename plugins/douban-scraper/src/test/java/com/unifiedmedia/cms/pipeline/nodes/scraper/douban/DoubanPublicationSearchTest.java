package com.unifiedmedia.cms.pipeline.nodes.scraper.douban;

import com.unifiedmedia.cms.pipeline.core.ScraperSearchRequest;
import org.jsoup.Jsoup;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class DoubanPublicationSearchTest {
    private final DoubanSearchProvider provider=new DoubanSearchProvider(){
        @Override org.jsoup.nodes.Document fetch(String url,String cookie){
            return url.contains("subject_search")?DoubanBookSearchPageParserTest.page("{\"items\":["+DoubanBookSearchPageParserTest.item(4913064)+"]}"):
                    Jsoup.parse(DoubanDetailClientTest.DETAIL,url);
        }
    };
    @Test void authorNarrowsPublicationCandidatesWithoutChangingTheirDetails(){
        var result=provider.search(ScraperSearchRequest.builder().title("活着").author("余华").build());
        assertEquals(1,result.size());assertEquals("作家出版社",((com.unifiedmedia.cms.pipeline.core.BookDetailDraft)result.get(0).getDetailDraft()).getPublisher());
        assertTrue(provider.search(ScraperSearchRequest.builder().title("活着").author("另一作者").build()).isEmpty());
        assertEquals(2,provider.getSearchFields().size());
    }
    @Test void isbnMustMatchTheEnrichedEdition(){
        var found=provider.search(ScraperSearchRequest.builder().title("9787506365437").build());assertEquals(1,found.size());
        assertEquals("9787506365437",found.get(0).getExtraData().get("isbn"));
        assertTrue(provider.search(ScraperSearchRequest.builder().title("9780140328721").build()).isEmpty());
    }
}
