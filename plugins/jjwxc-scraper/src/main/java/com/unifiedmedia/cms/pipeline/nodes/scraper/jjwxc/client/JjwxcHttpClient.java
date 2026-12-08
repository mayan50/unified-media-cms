package com.unifiedmedia.cms.pipeline.nodes.scraper.jjwxc.client;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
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
 * <p>
 * 每次调用只发一次请求；自动运行的重试预算由节点执行策略统一管理。
 */
public class JjwxcHttpClient implements AutoCloseable {

    private static final String[] USER_AGENTS = {
            "Mozilla/5.0 (Macintosh; Intel Mac OS X 10_15_7) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0.0.0 Safari/537.36",
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0.0.0 Safari/537.36",
            "Mozilla/5.0 (iPhone; CPU iPhone OS 16_0 like Mac OS X) AppleWebKit/605.1.15 (KHTML, like Gecko) Version/16.0 Mobile/15E148 Safari/604.1",
    };

    /** ★ D-3 修复：超时从 15s 增加到 30s，避免 WAP 搜索超时 */
    private static final int TIMEOUT_MS = 30000;


    /** UTF-8 Cookie 临时副本；close 时 best-effort 清零。 */
    private byte[] cookieBytes;
    private boolean closed;

    public JjwxcHttpClient() {
        this(null);
    }

    public JjwxcHttpClient(byte[] cookieBytes) {
        this.cookieBytes = cookieBytes != null && cookieBytes.length > 0
                ? Arrays.copyOf(cookieBytes, cookieBytes.length) : null;
    }

    /** 认证数据不进入公共元数据缓存；不暴露 Cookie 内容或派生指纹。 */
    public boolean hasAuthentication() { return cookieBytes != null; }

    /**
     * 请求 HTML 页面（PC / wap），自动处理 gb18030 编码和 gzip。
     */
    public String fetchHtml(String urlStr) throws Exception {
        byte[] bytes = fetchBytes(urlStr, "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8");
        String html = new String(bytes, StandardCharsets.UTF_8);
        if (html.contains("charset=gb") || html.contains("charset=GB")) html = new String(bytes, "gb18030");
        com.unifiedmedia.cms.pipeline.spi.MetadataSourceAccessGuard.check(html);
        return html;
    }

    /**
     * 请求 JSON 接口（AJAX），返回 UTF-8 字符串。
     */
    public String fetchJson(String urlStr) throws Exception {
        byte[] bytes = fetchBytes(urlStr, "application/json, text/javascript, */*; q=0.01");
        String response = new String(bytes, StandardCharsets.UTF_8);
        com.unifiedmedia.cms.pipeline.spi.MetadataSourceAccessGuard.check(response);
        return response;
    }

    // ────────────────── internal ──────────────────

    /** Overridable only for deterministic local timeout tests; production retains 30 seconds. */
    protected int timeoutMillis() { return TIMEOUT_MS; }
    protected long maxResponseBytes() { return Integer.MAX_VALUE; }

    private byte[] fetchBytes(String urlStr, String accept) throws Exception {
        ensureOpen();
        URL url = new URL(urlStr);
        HttpURLConnection conn = (HttpURLConnection) url.openConnection();
        String cookieHeader = null;
        try {
            conn.setRequestMethod("GET");
            conn.setRequestProperty("User-Agent", randomUA());
            conn.setRequestProperty("Accept", accept);
            conn.setRequestProperty("Accept-Language", "zh-CN,zh;q=0.9,en;q=0.8");
            conn.setRequestProperty("Accept-Encoding", "gzip");
            conn.setRequestProperty("Referer", "https://www.jjwxc.net/");
            if (cookieBytes != null) {
                // HttpURLConnection 最终只能接收 String；转换被限制在实际发请求之前的最小边界。
                cookieHeader = new String(cookieBytes, StandardCharsets.UTF_8);
                conn.setRequestProperty("Cookie", cookieHeader);
            }
            conn.setConnectTimeout(timeoutMillis());
            conn.setReadTimeout(timeoutMillis());

            int status=conn.getResponseCode();
            if(status==202) throw new com.unifiedmedia.cms.pipeline.spi.MetadataSourceException(
                    com.unifiedmedia.cms.pipeline.spi.MetadataSourceException.Reason.ACCESS_DENIED);
            if(status!=200) throw com.unifiedmedia.cms.pipeline.spi.MetadataSourceException.httpStatus(status);

            try (InputStream raw = conn.getInputStream();
                 InputStream input = "gzip".equalsIgnoreCase(conn.getContentEncoding())
                    ? new GZIPInputStream(raw) : raw;
                 ByteArrayOutputStream output = new ByteArrayOutputStream()) {
                byte[] buffer = new byte[8192];
                try {
                    int read;
                    while ((read = input.read(buffer)) != -1) {
                        if((long)output.size()+read>maxResponseBytes())throw new java.io.IOException("来源响应过大");
                        output.write(buffer, 0, read);
                    }
                    return output.toByteArray();
                } finally {
                    Arrays.fill(buffer, (byte) 0);
                }
            }
        } finally {
            // String 无法可靠清零，只缩短局部强引用生命周期；底层连接实现可能仍保留副本。
            cookieHeader = null;
            conn.disconnect();
        }
    }

    private String randomUA() {
        return USER_AGENTS[new Random().nextInt(USER_AGENTS.length)];
    }

    private void ensureOpen() {
        if (closed) throw new IllegalStateException("JjwxcHttpClient 已关闭");
    }

    @Override
    public void close() {
        if (cookieBytes != null) {
            Arrays.fill(cookieBytes, (byte) 0);
            cookieBytes = null;
        }
        closed = true;
    }

    /** 测试可见的非敏感状态。 */
    boolean isClosed() {
        return closed;
    }
}
