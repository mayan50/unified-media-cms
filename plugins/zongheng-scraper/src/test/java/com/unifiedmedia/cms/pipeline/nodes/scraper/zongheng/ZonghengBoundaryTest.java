package com.unifiedmedia.cms.pipeline.nodes.scraper.zongheng;
import com.unifiedmedia.cms.pipeline.spi.*;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;
class ZonghengBoundaryTest {
 @Test void unknownResponsesAreErrorsNotSuccessfulEmptySearches() {
  var client=new ZonghengClient(MetadataLookupCache.none(),()->{},url->"{}");
  var error=assertThrows(MetadataSourceException.class,()->client.search("测试小说"));
  assertFalse(error.toString().contains("Cookie"));
 }
 @Test void cancellationAndInvalidIdsNeverReachTheNetwork() {
  var client=new ZonghengClient(MetadataLookupCache.none(),()->{throw new IllegalStateException("cancelled");},url->{throw new AssertionError("unexpected network");});
  assertThrows(IllegalStateException.class,()->client.search("测试小说"));
  assertThrows(IllegalArgumentException.class,()->client.detail("../../42"));
 }
}
