package com.unifiedmedia.cms.pipeline.nodes.scraper.qqreading;
import com.unifiedmedia.cms.pipeline.spi.*;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;
class QqReadingBoundaryTest {
 @Test void emptyStructuredDetailsAreSourceErrors() {
  var client=new QqReadingClient(MetadataLookupCache.none(),()->{},url->"<script type='application/ld+json'></script>");
  assertThrows(MetadataSourceException.class,()->client.detail("42"));
 }
 @Test void unknownResponsesAreErrorsNotSuccessfulEmptySearches() {
  var client=new QqReadingClient(MetadataLookupCache.none(),()->{},url->"{}");
  var error=assertThrows(MetadataSourceException.class,()->client.search("测试小说"));
  assertFalse(error.toString().contains("Cookie"));
 }
 @Test void cancellationAndInvalidIdsNeverReachTheNetwork() {
  var client=new QqReadingClient(MetadataLookupCache.none(),()->{throw new IllegalStateException("cancelled");},url->{throw new AssertionError("unexpected network");});
  assertThrows(IllegalStateException.class,()->client.search("测试小说"));
  assertThrows(IllegalArgumentException.class,()->client.detail("../../42"));
 }
}
