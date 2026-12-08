package com.unifiedmedia.cms.pipeline.nodes.scraper.fanqie;
import com.unifiedmedia.cms.pipeline.spi.*;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;
class FanqieBoundaryTest {
 @Test void unknownResponsesAreErrorsNotSuccessfulEmptySearches() {
  var client=new FanqieClient(MetadataLookupCache.none(),()->{},url->"{}");
  var error=assertThrows(MetadataSourceException.class,()->client.search("测试小说"));
  assertFalse(error.toString().contains("Cookie"));
 }
 @Test void cancellationAndInvalidIdsNeverReachTheNetwork() {
  var client=new FanqieClient(MetadataLookupCache.none(),()->{throw new IllegalStateException("cancelled");},url->{throw new AssertionError("unexpected network");});
  assertThrows(IllegalStateException.class,()->client.search("测试小说"));
  assertThrows(IllegalArgumentException.class,()->client.detail("../../42"));
 }
}
