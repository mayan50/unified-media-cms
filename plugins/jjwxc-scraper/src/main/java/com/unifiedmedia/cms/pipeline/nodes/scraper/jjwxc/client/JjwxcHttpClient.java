package com.unifiedmedia.cms.pipeline.nodes.scraper.jjwxc.client;

import java.io.BufferedReader;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.Random;
import java.util.zip.GZIPInputStream;

/**
 * 晋江文学城 HTTP 客户端，封装请求、编码处理和 gzip 解压。
 * <p>
 * 晋江有三个可访问域名：
 * <ul>
 *   <li>www.jjwxc.net — PC 版，详情页有封面图</li>
 *   <li>wap.jjwxc.net — 手机版，搜索覆盖面广，详情页信息丰富</li>
 *   <li>app.jjwxc.net — APP 接口，需要认证，暂不可用</li>
 * </ul>
 */
public class JjwxcHttpClient {

    private static final String[] USER_AGENTS = {
            "Mozilla/5.0 (Macintosh; Intel Mac OS X 10_15_7) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0.0.0 Safari/537.36",
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0.0.0 Safari/537.36",
            "Mozilla/5.0 (iPhone; CPU iPhone OS 16_0 like Mac OS X) AppleWebKit/605.1.15 (KHTML, like Gecko) Version/16.0 Mobile/15E148 Safari/604.1",
    };

    private static final int TIMEOUT_MS = 15000;

    private final String cookie;

    public JjwxcHttpClient() {
        this(null);
    }

    public JjwxcHttpClient(String cookie) {
        this.cookie = cookie;
    }

    /**
     * 请求 HTML 页面（PC / wap），自动处理 gb18030 编码和 gzip。
     */
    public String fetchHtml(String urlStr) throws Exception {
        byte[] bytes = fetchBytes(urlStr, "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8");
        String html = new String(bytes, StandardCharsets.UTF_8);
        if (html.contains("charset=gb") || html.contains("charset=GB")) {
            html = new String(bytes, "gb18030");
        }
        return html;
    }

    /**
     * 请求 JSON 接口（AJAX），返回 UTF-8 字符串。
     */
    public String fetchJson(String urlStr) throws Exception {
        byte[] bytes = fetchBytes(urlStr, "application/json, text/javascript, */*; q=0.01");
        return new String(bytes, StandardCharsets.UTF_8);
    }

    // ────────────────── internal ──────────────────

    private byte[] fetchBytes(String urlStr, String accept) throws Exception {
        URL url = new URL(urlStr);
        HttpURLConnection conn = (HttpURLConnection) url.openConnection();
        conn.setRequestMethod("GET");
        conn.setRequestProperty("User-Agent", randomUA());
        conn.setRequestProperty("Accept", accept);
        conn.setRequestProperty("Accept-Language", "zh-CN,zh;q=0.9,en;q=0.8");
        conn.setRequestProperty("Accept-Encoding", "gzip");
        conn.setRequestProperty("Referer", "https://www.jjwxc.net/");
        if (cookie != null && !cookie.isBlank()) {
            conn.setRequestProperty("Cookie", cookie);
        }
        conn.setConnectTimeout(TIMEOUT_MS);
        conn.setReadTimeout(TIMEOUT_MS);

        InputStream is = conn.getInputStream();
        if ("gzip".equalsIgnoreCase(conn.getContentEncoding())) {
            is = new GZIPInputStream(is);
        }

        ByteArrayOutputStream baos = new ByteArrayOutputStream();
        byte[] buf = new byte[8192];
        int n;
        while ((n = is.read(buf)) != -1) {
            baos.write(buf, 0, n);
        }
        is.close();
        return baos.toByteArray();
    }

    private String randomUA() {
        return USER_AGENTS[new Random().nextInt(USER_AGENTS.length)];
    }
}
