package com.unifiedmedia.cms.pipeline.nodes.scraper.qimao;
import com.unifiedmedia.cms.pipeline.spi.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import static org.junit.jupiter.api.Assertions.*;
class QimaoBoundaryTest {
 @ParameterizedTest @CsvSource({"green,完结,完结", "orange,连载中,连载"})
 void completionUsesExplicitStatusLabels(String color,String label,String expected) {
  String html="<div class='book-information'><h1 class='title'><span class='txt'>测试小说</span></h1>"
   +"<a href='/zuozhe/1/'>测试作者</a><div class='tags-wrap'><em class='"+color+"'>"+label+"</em></div></div>";
  var client=new QimaoClient(MetadataLookupCache.none(),()->{},url->html);
  assertEquals(expected,client.detail("42").status());
 }
 @Test void unknownResponsesAreErrorsNotSuccessfulEmptySearches() {
  var client=new QimaoClient(MetadataLookupCache.none(),()->{},url->"{}");
  var error=assertThrows(MetadataSourceException.class,()->client.search("测试小说"));
  assertFalse(error.toString().contains("Cookie"));
 }
 @Test void cancellationAndInvalidIdsNeverReachTheNetwork() {
  var client=new QimaoClient(MetadataLookupCache.none(),()->{throw new IllegalStateException("cancelled");},url->{throw new AssertionError("unexpected network");});
  assertThrows(IllegalStateException.class,()->client.search("测试小说"));
  assertThrows(IllegalArgumentException.class,()->client.detail("../../42"));
 }
}
