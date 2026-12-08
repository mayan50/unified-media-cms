package com.unifiedmedia.cms.pipeline.nodes.scraper.jjwxc.client;
import com.unifiedmedia.cms.pipeline.nodes.scraper.jjwxc.parser.*;
import com.unifiedmedia.cms.pipeline.spi.MetadataLookupCache;
import org.junit.jupiter.api.Test;
import java.util.*;
import java.util.concurrent.atomic.AtomicInteger;
import static org.junit.jupiter.api.Assertions.*;
class JjwxcAuthorClientTest {
    @Test void pcAndWapDuplicateNamesAreOneAuthorButDistinctCoauthorsAreNot() {
        assertEquals("小林",JjwxcAuthorClient.singleAuthor(List.of("小林"," 小林 ")));
        assertNull(JjwxcAuthorClient.singleAuthor(List.of("小林","山川")));
        assertNull(JjwxcAuthorClient.singleAuthor(null));
    }
    static String page(String biography){return "<span itemprop='name'>小林</span><div itemprop='description'>"+biography+"</div><a href='onebook.php?novelid=9'>不跟随作品</a>";}
    @Test void selectedBookAuthorLinkProvidesIdButForeignLinksDoNot() {
        var good=new MergedDetail();PcDetailParser.parse("<span itemprop=author><a href='//www.jjwxc.net/oneauthor.php?authorid=123'>小林</a></span>",good);
        assertEquals("123",good.getExtra().get("authorId"));
        var nested=new MergedDetail();PcDetailParser.parse("<a href='http://www.jjwxc.net/oneauthor.php?authorid=456'><span itemprop=author>小林</span></a>",nested);
        assertEquals("456",nested.getExtra().get("authorId"));
        var bad=new MergedDetail();PcDetailParser.parse("<span itemprop=author><a href='https://other.example/oneauthor.php?authorid=123'>小林</a></span>",bad);
        assertFalse(bad.getExtra().containsKey("authorId"));
    }
    @Test void biographyHasIndependentNameEvidenceAndPlaceholderIsNotBiography() {
        assertEquals("喜欢写故事。",JjwxcAuthorClient.parse(page("喜欢写故事。"),"小林","123").get("biography"));
        assertFalse(JjwxcAuthorClient.parse(page("该作者尚未作自我介绍……"),"小林","123").containsKey("biography"));
        assertThrows(IllegalArgumentException.class,()->JjwxcAuthorClient.parse(page("介绍"),"另一人","123"));
    }
    @Test void cachedAuthorIsReusedAcrossBooksWithOneRequestAndNoBookTraversal() {
        var cache=new JjwxcMetadataCacheTest.MemoryCache();var count=new AtomicInteger();
        var client=new JjwxcAuthorClient(cache,url->{assertEquals("https://www.jjwxc.net/oneauthor.php?authorid=123",url);count.incrementAndGet();return page("介绍");});
        assertEquals(client.lookup("小林","123"),client.lookup("小林","123"));assertEquals(1,count.get());
        assertTrue(client.lookup("小林","../bad").isEmpty());assertEquals(1,count.get());
    }
    @Test void unavailableOrWrongIdentityKeepsOnlyBookProvenHomepageAndDoesNotCacheFailure() {
        var cache=new JjwxcMetadataCacheTest.MemoryCache();var client=new JjwxcAuthorClient(cache,url->page("介绍"));
        var result=client.lookup("别人","123");assertFalse(result.containsKey("biography"));assertTrue(result.containsKey("url"));assertTrue(cache.saved.isEmpty());
        assertFalse(new JjwxcAuthorClient(MetadataLookupCache.none(),url->{throw new IllegalStateException();}).lookup("小林","123").containsKey("biography"));
    }
    @Test void publicCardFactsAreSeparateAndBothCustomAndAssignedPortraitsAreKept() {
        String html="<title>小林 的专栏:山海间_晋江文学城|晋江原创网</title><table><tr><td><img src='//static.jjwxc.net/author/123.png'>被收藏数：1,268</td><td>"+page("该作者尚未作自我介绍……")+"<div><p><strong>主人告示</strong></p><br><marquee height=100/>欢迎来我家看故事^^<script>bad()</script></marquee></div></td></tr></table><img src='https://other.example/not-author.jpg'>";
        var profile=JjwxcAuthorClient.parse(html,"小林","123");
        assertEquals("山海间",profile.get("columnName"));assertEquals("1268",profile.get("favoriteCount"));assertEquals("欢迎来我家看故事^^",profile.get("announcement"));assertEquals("https://static.jjwxc.net/author/123.png",profile.get("avatarUrl"));assertFalse(profile.containsKey("biography"));assertEquals(JjwxcAuthorClient.PROFILE_VERSION,profile.get("profileVersion"));
        assertEquals("https://static.jjwxc.net/tmp/guanli/authordefaultcover/default.png",JjwxcAuthorClient.parse(html.replace("src='//static.jjwxc.net/author/123.png'","class=authordefaultimage src='http://static.jjwxc.net/tmp/guanli/authordefaultcover/default.png'"),"小林","123").get("avatarUrl"));
        assertFalse(JjwxcAuthorClient.parse(html.replace("//static.jjwxc.net/author/123.png","https://unrelated.example/not-author.jpg"),"小林","123").containsKey("avatarUrl"));
    }
}
