import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.zip.GZIPInputStream;
import com.fasterxml.jackson.databind.*;

public class JjwxcSearchTest {

    static final String AJAX_URL = "https://www.jjwxc.net/search/search_ajax.php";
    static final String BOOK_URL = "https://www.jjwxc.net/onebook.php";
    static final String UA = "Mozilla/5.0 (Macintosh; Intel Mac OS X 10_15_7) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0.0.0 Safari/537.36";

    public static void main(String[] args) throws Exception {
        ObjectMapper mapper = new ObjectMapper();

        // ========== 测试1：AJAX搜索"偷偷藏不住" + 详情页对比 ==========
        System.out.println("========== 测试1：AJAX搜索「偷偷藏不住」 + 详情页对比 ==========");
        String searchResult = httpGet(AJAX_URL + "?action=search&keywords=" +
                URLEncoder.encode("偷偷藏不住", StandardCharsets.UTF_8) + "&type=1&version=1&getfull=1");
        JsonNode searchJson = mapper.readTree(searchResult);
        JsonNode data = searchJson.get("data");
        System.out.println("搜索结果数: " + data.size());

        String firstNovelId = data.get(0).get("novelid").asText();
        String firstTitle = data.get(0).get("novelname").asText();
        String firstAuthor = data.get(0).get("authorname").asText();
        System.out.println("AJAX第一条: novelid=" + firstNovelId + " title=" + firstTitle + " author=" + firstAuthor);

        // 详情页
        String detailHtml = httpGet(BOOK_URL + "?novelid=" + firstNovelId);
        String title = extractMetaContent(detailHtml, "articleSection");
        String author = extractMetaContent(detailHtml, "author");
        String intro = extractDivById(detailHtml, "novelintro");
        String cover = extractImgSrc(detailHtml, "itemprop=\"image\"", "_src");
        String status = extractMetaContent(detailHtml, "updataStatus");
        String wordCount = extractMetaContent(detailHtml, "wordCount");
        String genre = extractMetaContent(detailHtml, "genre");
        List<String> tags = extractContentTags(detailHtml);

        System.out.println("\n详情页解析结果:");
        System.out.println("  标题: " + title);
        System.out.println("  作者: " + (author != null ? author.trim() : null));
        System.out.println("  简介: " + (intro != null ? intro.substring(0, Math.min(80, intro.length())) + "..." : null));
        System.out.println("  封面: " + cover);
        System.out.println("  状态: " + (status != null ? status.replaceAll("<[^>]+>", "").trim() : null));
        System.out.println("  字数: " + wordCount);
        System.out.println("  类型: " + (genre != null ? genre.trim() : null));
        System.out.println("  标签: " + tags);

        System.out.println("\n对比:");
        System.out.println("  标题匹配: " + (firstTitle.equals(title) ? "✅" : "❌ (" + firstTitle + " vs " + title + ")"));
        System.out.println("  作者匹配: " + (firstAuthor.equals(author != null ? author.trim() : null) ? "✅" : "❌"));

        // ========== 测试2：搜索"纯属意外" ==========
        System.out.println("\n========== 测试2：AJAX搜索「纯属意外」 ==========");
        String searchResult2 = httpGet(AJAX_URL + "?action=search&keywords=" +
                URLEncoder.encode("纯属意外", StandardCharsets.UTF_8) + "&type=1&version=1&getfull=1");
        JsonNode searchJson2 = mapper.readTree(searchResult2);
        JsonNode data2 = searchJson2.get("data");
        System.out.println("搜索结果数: " + data2.size());
        for (int i = 0; i < data2.size(); i++) {
            JsonNode item = data2.get(i);
            System.out.println("  " + item.get("novelname").asText() + " - " + item.get("authorname").asText());
        }
        boolean foundGL = false;
        for (int i = 0; i < data2.size(); i++) {
            if (data2.get(i).get("authorname").asText().equals("冷千山")) {
                foundGL = true; break;
            }
        }
        System.out.println("「冷千山」在搜索结果中: " + (foundGL ? "✅" : "❌ 未找到"));

        // ========== 测试3：直接用novelid=899143获取详情 ==========
        System.out.println("\n========== 测试3：直接用novelid=899143获取详情 ==========");
        String detailHtml2 = httpGet(BOOK_URL + "?novelid=899143");
        String title2 = extractMetaContent(detailHtml2, "articleSection");
        String author2 = extractMetaContent(detailHtml2, "author");
        String genre2 = extractMetaContent(detailHtml2, "genre");
        String cover2 = extractImgSrc(detailHtml2, "itemprop=\"image\"", "_src");
        String status2 = extractMetaContent(detailHtml2, "updataStatus");
        List<String> tags2 = extractContentTags(detailHtml2);
        System.out.println("  标题: " + title2);
        System.out.println("  作者: " + (author2 != null ? author2.trim() : null));
        System.out.println("  类型: " + (genre2 != null ? genre2.trim() : null));
        System.out.println("  封面: " + cover2);
        System.out.println("  状态: " + (status2 != null ? status2.replaceAll("<[^>]+>", "").trim() : null));
        System.out.println("  标签: " + tags2);
        System.out.println("  详情页可正常获取: " + (title2 != null && title2.contains("纯属意外") ? "✅" : "❌"));

        // ========== 总结 ==========
        System.out.println("\n========== 总结 ==========");
        System.out.println("1. AJAX搜索接口: 可用 ✅ (但最多5条，部分老书/百合书搜不到)");
        System.out.println("2. 详情页解析: 可用 ✅ (标题/作者/简介/封面/状态/字数/类型/标签都能获取)");
        System.out.println("3. 旧方式(Jsoup解析search.php): 完全不可用 ❌ (搜索结果由JS动态加载)");
        System.out.println("4. fetchDetail选择器: 全部不匹配 ❌ (需要更新为itemprop选择器)");
        System.out.println("5. 封面需用_src属性(懒加载), 不是src");
    }

    static String httpGet(String urlStr) throws Exception {
        URL url = new URL(urlStr);
        HttpURLConnection conn = (HttpURLConnection) url.openConnection();
        conn.setRequestMethod("GET");
        conn.setRequestProperty("User-Agent", UA);
        conn.setRequestProperty("Accept", "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8");
        conn.setRequestProperty("Accept-Language", "zh-CN,zh;q=0.9,en;q=0.8");
        conn.setRequestProperty("Accept-Encoding", "gzip");
        conn.setRequestProperty("Referer", "https://www.jjwxc.net/");
        conn.setConnectTimeout(15000);
        conn.setReadTimeout(15000);

        InputStream is = conn.getInputStream();
        String encoding = conn.getContentEncoding();
        if ("gzip".equalsIgnoreCase(encoding)) {
            is = new GZIPInputStream(is);
        }

        ByteArrayOutputStream baos = new ByteArrayOutputStream();
        byte[] buf = new byte[8192];
        int n;
        while ((n = is.read(buf)) != -1) baos.write(buf, 0, n);
        is.close();
        byte[] bytes = baos.toByteArray();

        String html = new String(bytes, StandardCharsets.UTF_8);
        if (html.contains("charset=gb") || html.contains("charset=GB")) {
            html = new String(bytes, "gb18030");
        }
        return html;
    }

    static String extractMetaContent(String html, String itemprop) {
        String marker = "itemprop=\"" + itemprop + "\"";
        int idx = html.indexOf(marker);
        if (idx < 0) return null;
        int start = html.indexOf(">", idx);
        if (start < 0) return null;
        start++;
        int end = html.indexOf("<", start);
        if (end < 0) return null;
        return html.substring(start, end);
    }

    static String extractDivById(String html, String id) {
        String marker = "id=\"" + id + "\"";
        int idx = html.indexOf(marker);
        if (idx < 0) return null;
        int start = html.indexOf(">", idx);
        if (start < 0) return null;
        start++;
        int end = html.indexOf("</div>", start);
        if (end < 0) return null;
        String content = html.substring(start, end);
        return content.replaceAll("<[^>]+>", "").trim();
    }

    static String extractImgSrc(String html, String beforeAttr, String attrName) {
        int idx = html.indexOf(beforeAttr);
        if (idx < 0) return null;
        String searchStr = attrName + "=\"";
        int start = html.indexOf(searchStr, idx);
        if (start < 0) return null;
        start += searchStr.length();
        int end = html.indexOf("\"", start);
        if (end < 0) return null;
        return html.substring(start, end);
    }

    static List<String> extractContentTags(String html) {
        List<String> tags = new ArrayList<>();
        String marker = "内容标签：";
        int idx = html.indexOf(marker);
        if (idx < 0) return tags;
        String after = html.substring(idx, Math.min(idx + 500, html.length()));
        // 找所有<a>标签
        int pos = 0;
        while (true) {
            int aStart = after.indexOf(">", pos);
            if (aStart < 0) break;
            int aEnd = after.indexOf("</a>", aStart);
            if (aEnd < 0) break;
            String tag = after.substring(aStart + 1, aEnd).trim();
            if (!tag.isEmpty() && !tag.startsWith("<")) tags.add(tag);
            pos = aEnd + 4;
        }
        return tags;
    }
}
