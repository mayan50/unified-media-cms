package com.unifiedmedia.cms.pipeline.nodes.scraper.jjwxc.client;

import com.unifiedmedia.cms.pipeline.payload.ScrapeCandidate;
import org.junit.jupiter.api.*;
import static org.junit.jupiter.api.Assertions.*;

import java.util.List;

class JjwxcSearchClientTest {
    @Test void challengePageDoesNotTriggerAjaxFallback() {
        try(var http=new JjwxcHttpClient() {
            @Override public String fetchHtml(String url) {return "<html><title>晋江文学城 - 安全验证</title></html>";}
            @Override public String fetchJson(String url) {throw new AssertionError("Must not retry a challenge via another endpoint");}
        }) {
            var error=assertThrows(com.unifiedmedia.cms.pipeline.spi.MetadataSourceException.class,
                    ()->new JjwxcSearchClient(http).search("测试",null));
            assertEquals(com.unifiedmedia.cms.pipeline.spi.MetadataSourceException.Reason.ACCESS_DENIED,error.getReason());
        }
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(ints={401,403,429})
    void authenticationAndAccessDenialDoNotFallBackToMoreRequests(int status) {
        try(var http=new JjwxcHttpClient() {
            @Override public String fetchHtml(String url) {throw com.unifiedmedia.cms.pipeline.spi.MetadataSourceException.httpStatus(status);}
            @Override public String fetchJson(String url) {throw new AssertionError("Must not hide access failure with fallback");}
        }) {
            var failure=assertThrows(com.unifiedmedia.cms.pipeline.spi.MetadataSourceException.class,
                    ()->new JjwxcSearchClient(http).search("测试",null));
            assertEquals(com.unifiedmedia.cms.pipeline.spi.MetadataSourceException.httpStatus(status).getReason(),failure.getReason());
        }
    }

    @Test void totalRequestFailureIsNotAnEmptyResult() {
        try (var http = new JjwxcHttpClient() {
            @Override public String fetchHtml(String url) throws Exception { throw new java.io.IOException("fixture-token-private"); }
            @Override public String fetchJson(String url) throws Exception { throw new java.net.SocketTimeoutException("fixture-token-private"); }
        }) {
            var error = assertThrows(com.unifiedmedia.cms.pipeline.spi.MetadataSourceException.class,
                    () -> new JjwxcSearchClient(http).search("虚构测试书", null));
            assertEquals(com.unifiedmedia.cms.pipeline.spi.MetadataSourceException.Reason.TIMEOUT, error.getReason());
            assertFalse(error.toString().contains("fixture-token-private"));
            assertNull(error.getCause());
        }
    }

    @Test void fallbackSuccessAndSuccessfulEmptySearchRemainSupported() {
        try (var http = new JjwxcHttpClient() {
            @Override public String fetchHtml(String url) throws Exception { throw new java.io.IOException(); }
            @Override public String fetchJson(String url) { return "{\"status\":200,\"data\":[{\"novelid\":\"1\",\"novelname\":\"虚构测试书\"}]}"; }
        }) {
            assertEquals(1, new JjwxcSearchClient(http).search("虚构测试书", null).size());
        }
        try (var http = new JjwxcHttpClient() {
            @Override public String fetchHtml(String url) { return "<html>没有匹配作品</html>"; }
            @Override public String fetchJson(String url) throws Exception { throw new java.io.IOException(); }
        }) {
            assertTrue(new JjwxcSearchClient(http).search("虚构测试书", null).isEmpty());
        }
    }

    // ==================== WAP 搜索结果解析 ====================

    @Nested
    @DisplayName("parseWapResults")
    class ParseWapResults {
        @Test
        @DisplayName("解析标准 WAP 搜索结果")
        void standardWapResults() {
            JjwxcSearchClient client = new JjwxcSearchClient(null);
            String html = """
                <a href="/book2/3676002">余生为期</a> --- <a href="/wapauthor/12345">闵然</a>
                <a href="/book2/899143">偷偷藏不住</a> --- <a href="/wapauthor/67890">竹已</a>
                """;
            List<ScrapeCandidate> results = client.parseWapResults(html, null);
            assertEquals(2, results.size());
            assertEquals("余生为期", results.get(0).title());
            assertEquals("3676002", results.get(0).externalId());
            assertEquals("闵然", results.get(0).authors().get(0));
            assertEquals("偷偷藏不住", results.get(1).title());
        }

        @Test
        @DisplayName("作者过滤：只返回匹配的")
        void authorFiltering() {
            JjwxcSearchClient client = new JjwxcSearchClient(null);
            String html = """
                <a href="/book2/3676002">余生为期</a> --- <a href="/wapauthor/12345">闵然</a>
                <a href="/book2/899143">偷偷藏不住</a> --- <a href="/wapauthor/67890">竹已</a>
                """;
            List<ScrapeCandidate> results = client.parseWapResults(html, "闵然");
            assertEquals(1, results.size());
            assertEquals("余生为期", results.get(0).title());
        }

        @Test
        @DisplayName("作者模糊匹配：包含关系")
        void authorFuzzyMatch() {
            JjwxcSearchClient client = new JjwxcSearchClient(null);
            String html = """
                <a href="/book2/1">书名</a> --- <a href="/wapauthor/1">冷千山</a>
                """;
            // "千山" 包含于 "冷千山"
            List<ScrapeCandidate> results = client.parseWapResults(html, "千山");
            assertEquals(1, results.size());
        }

        @Test
        @DisplayName("正常无结果页面返回空列表")
        void validEmptySearchPage() {
            JjwxcSearchClient client = new JjwxcSearchClient(null);
            List<ScrapeCandidate> results = client.parseWapResults("<html><body><div>晋江文学城 搜索结果：没有找到匹配作品</div></body></html>", null);
            assertTrue(results.isEmpty());
        }

        @Test
        @DisplayName("空 HTML 判定为响应结构异常而非无结果")
        void emptyHtml() {
            JjwxcSearchClient client = new JjwxcSearchClient(null);
            var ex = assertThrows(com.unifiedmedia.cms.pipeline.spi.MetadataSourceException.class,
                    () -> client.parseWapResults("", null));
            assertEquals(com.unifiedmedia.cms.pipeline.spi.MetadataSourceException.Reason.INVALID_RESPONSE, ex.getReason());
        }

        @Test
        @DisplayName("结构异常 HTML 判定为 INVALID_RESPONSE 而非无结果")
        void noMatchFormat() {
            JjwxcSearchClient client = new JjwxcSearchClient(null);
            var ex = assertThrows(com.unifiedmedia.cms.pipeline.spi.MetadataSourceException.class,
                    () -> client.parseWapResults("<div>不相关的HTML</div>", null));
            assertEquals(com.unifiedmedia.cms.pipeline.spi.MetadataSourceException.Reason.INVALID_RESPONSE, ex.getReason());
        }

        @Test
        @DisplayName("WAP 与 AJAX 均返回结构异常时抛出 INVALID_RESPONSE 而不伪装无结果")
        void wapAndAjaxBothMalformedThrowsInvalidResponse() {
            JjwxcHttpClient malformed = new JjwxcHttpClient() {
                @Override public String fetchHtml(String url) { return "<html><body><div>502 Unexpected Layout</div></body></html>"; }
                @Override public String fetchJson(String url) { return "<html>not-json</html>"; }
            };
            JjwxcSearchClient client = new JjwxcSearchClient(malformed);
            var ex = assertThrows(com.unifiedmedia.cms.pipeline.spi.MetadataSourceException.class,
                    () -> client.search("余生为期", null));
            assertEquals(com.unifiedmedia.cms.pipeline.spi.MetadataSourceException.Reason.INVALID_RESPONSE, ex.getReason());
        }
    }

    // ==================== AJAX 搜索结果解析 ====================

    @Nested
    @DisplayName("parseAjaxResults")
    class ParseAjaxResults {
        @Test
        @DisplayName("解析标准 AJAX 搜索结果")
        void standardAjaxResults() {
            JjwxcSearchClient client = new JjwxcSearchClient(null);
            String json = """
                {
                  "status": 200,
                  "data": [
                    {"novelid": "3676002", "novelname": "余生为期", "authorname": "闵然", "authorid": "12345"},
                    {"novelid": "899143", "novelname": "偷偷藏不住", "authorname": "竹已", "authorid": "67890"}
                  ]
                }
                """;
            List<ScrapeCandidate> results = client.parseAjaxResults(json, null);
            assertEquals(2, results.size());
            assertEquals("余生为期", results.get(0).title());
            assertEquals("3676002", results.get(0).externalId());
        }

        @Test
        @DisplayName("status != 200 明确返回来源响应错误")
        void non200Status() {
            JjwxcSearchClient client = new JjwxcSearchClient(null);
            String json = "{\"status\": 404, \"data\": []}";
            assertThrows(com.unifiedmedia.cms.pipeline.spi.MetadataSourceException.class,
                    () -> client.parseAjaxResults(json, null));
        }

        @Test
        @DisplayName("无效 JSON 不伪装为无结果")
        void invalidJson() {
            JjwxcSearchClient client = new JjwxcSearchClient(null);
            assertThrows(com.unifiedmedia.cms.pipeline.spi.MetadataSourceException.class,
                    () -> client.parseAjaxResults("not json", null));
        }

        @Test
        @DisplayName("跳过缺少 novelid 的条目")
        void skipEntriesWithoutNovelId() {
            JjwxcSearchClient client = new JjwxcSearchClient(null);
            String json = """
                {
                  "status": 200,
                  "data": [
                    {"novelname": "无ID的书", "authorname": "作者"},
                    {"novelid": "3676002", "novelname": "有ID的书", "authorname": "作者"}
                  ]
                }
                """;
            List<ScrapeCandidate> results = client.parseAjaxResults(json, null);
            assertEquals(1, results.size());
            assertEquals("有ID的书", results.get(0).title());
        }
    }
}
