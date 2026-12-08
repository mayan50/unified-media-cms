package com.unifiedmedia.cms.pipeline.nodes.scraper.seventeenk;
import com.unifiedmedia.cms.pipeline.spi.*;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;
class SeventeenKBoundaryTest {
 @Test void readsCategoriesFromTheBookBreadcrumbAndInformationTable() {
  String html="<meta property='og:url' content='https://www.17k.com/book/42.html'>"
   +"<div class='BookInfo'><div class='Info'><h1>测试小说</h1></div></div><div class='author'><a class='name'>测试作者</a></div>"
   +"<div class='infoPath'><a href='/all/book/2.html'>玄幻奇幻</a></div>"
   +"<div id='bookInfo'><a href='/all/book/2_21.html'>东方玄幻</a></div>";
  var client=new SeventeenKClient(MetadataLookupCache.none(),()->{},url->html);
  assertEquals(java.util.List.of("玄幻奇幻","东方玄幻"),client.detail("42").categories());
 }
 @Test void unknownResponsesAreErrorsNotSuccessfulEmptySearches() {
  var client=new SeventeenKClient(MetadataLookupCache.none(),()->{},url->"{}");
  var error=assertThrows(MetadataSourceException.class,()->client.search("测试小说"));
  assertFalse(error.toString().contains("Cookie"));
 }
 @Test void browserChallengeIsReportedAsAccessDenied() {
  String html = "<html><script>/* acw_sc__v2 document.cookie */</script></html>";
  var client = new SeventeenKClient(MetadataLookupCache.none(), () -> {}, url -> html);
  var error = assertThrows(MetadataSourceException.class, () -> client.search("测试小说"));
  assertEquals(MetadataSourceException.Reason.ACCESS_DENIED, error.getReason());
 }
 @Test void cancellationAndInvalidIdsNeverReachTheNetwork() {
  var client=new SeventeenKClient(MetadataLookupCache.none(),()->{throw new IllegalStateException("cancelled");},url->{throw new AssertionError("unexpected network");});
  assertThrows(IllegalStateException.class,()->client.search("测试小说"));
  assertThrows(IllegalArgumentException.class,()->client.detail("../../42"));
 }
}
