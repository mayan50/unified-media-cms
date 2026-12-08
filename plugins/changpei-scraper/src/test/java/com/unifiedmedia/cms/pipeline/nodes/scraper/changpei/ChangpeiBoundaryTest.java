package com.unifiedmedia.cms.pipeline.nodes.scraper.changpei;
import com.unifiedmedia.cms.pipeline.spi.*;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;
class ChangpeiBoundaryTest {
 @Test void unknownResponsesAreErrorsNotSuccessfulEmptySearches() {
  var client=new ChangpeiClient(MetadataLookupCache.none(),()->{},url->"{}");
  var error=assertThrows(MetadataSourceException.class,()->client.search("测试小说"));
  assertFalse(error.toString().contains("Cookie"));
 }
 @Test void cancellationAndInvalidIdsNeverReachTheNetwork() {
  var client=new ChangpeiClient(MetadataLookupCache.none(),()->{throw new IllegalStateException("cancelled");},url->{throw new AssertionError("unexpected network");});
  assertThrows(IllegalStateException.class,()->client.search("测试小说"));
  assertThrows(IllegalArgumentException.class,()->client.detail("../../42"));
 }
 @Test void needsSelectionEmitsStructuredCandidatesWithExternalIdAndAuthor() {
  String searchJson = """
    {"code":200,"data":{"count":2,"list":[
      {"novel_id":"8001","novel_name":"余生为期","novel_author":"闵然","novel_desc":"长佩版简介","novel_cover":"https://img.example/1.jpg","novel_type":"现代"},
      {"novel_id":"8002","novel_name":"余生为期","novel_author":"其他作者","novel_desc":"同名异作","novel_cover":"https://img.example/2.jpg","novel_type":"现代"}
    ]}}
    """;
  var plugin = new ChangpeiMetadataPlugin(url -> searchJson);
  var result = plugin.lookup(new com.unifiedmedia.cms.organizer.spi.BookMetadataPlugin.Input(
    "余生为期", null, null, null, MetadataLookupCache.none(), () -> null, () -> {}));
  assertEquals(com.unifiedmedia.cms.organizer.spi.BookMetadataPlugin.Status.NEEDS_SELECTION, result.status());
  assertNotNull(result.selection());
  assertEquals(2, result.selection().candidates().size());
  var first = result.selection().candidates().get(0);
  assertEquals("changpei", first.source());
  assertEquals("8001", first.externalId());
  assertEquals("余生为期", first.title());
  assertEquals(java.util.List.of("闵然"), first.authors());
  assertTrue(first.isAdoptable());
 }
 @Test void nearTitleSameAuthorOnlyResultIsNotDirectFound() {
  // 真实长佩插件逻辑 + 受控搜索响应：查询《长安十二时辰·前传》/马伯庸，来源仅返回《长安十二时辰·后传》/马伯庸（无 ISBN）
  String searchJson = """
    {"code":200,"data":{"count":1,"list":[
      {"novel_id":"9001","novel_name":"长安十二时辰·后传","novel_author":"马伯庸","novel_desc":"后传简介","novel_cover":"https://img.example/9.jpg","novel_type":"历史"}
    ]}}
    """;
  var plugin = new ChangpeiMetadataPlugin(url -> {
    if (url.contains("detail") || url.contains("novel_id=9001")) {
      throw new AssertionError("近名另一部作品不应触发详情抓取并直接返回 FOUND");
    }
    return searchJson;
  });
  var result = plugin.lookup(new com.unifiedmedia.cms.organizer.spi.BookMetadataPlugin.Input(
    "长安十二时辰·前传", "马伯庸", null, null, MetadataLookupCache.none(), () -> null, () -> {}));
  assertNotEquals(com.unifiedmedia.cms.organizer.spi.BookMetadataPlugin.Status.FOUND, result.status());
 }
}
