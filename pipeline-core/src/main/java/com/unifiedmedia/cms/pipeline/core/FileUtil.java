package com.unifiedmedia.cms.pipeline.core;

import lombok.extern.slf4j.Slf4j;

import java.io.IOException;
import java.net.URLDecoder;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

@Slf4j
public final class FileUtil {

    /** 尝试顺序：UTF-8 → GBK → GB2312 → 系统默认 */
    private static final List<Charset> CHARSET_ORDER = List.of(
            StandardCharsets.UTF_8,
            Charset.forName("GBK"),
            Charset.forName("GB2312"),
            Charset.defaultCharset()
    );

    public static String readString(Path path) throws IOException {
        for (Charset cs : CHARSET_ORDER) {
            try {
                String content = Files.readString(path, cs);
                if (!content.isEmpty()) {
                    log.debug("[FileUtil] Read {} with charset {}", path.getFileName(), cs.name());
                    return content;
                }
            } catch (IOException ignored) {
                // try next charset
            }
        }
        // 最后兜底：用 ISO-8859-1 读（不会抛异常）
        try {
            return Files.readString(path, StandardCharsets.ISO_8859_1);
        } catch (IOException e) {
            throw new IOException("Cannot read file: " + path, e);
        }
    }

    public static byte[] readAllBytes(Path path) throws IOException {
        return Files.readAllBytes(path);
    }

    /**
     * 对不规范的文件名做基础清洗。
     * <p>
     * 主要处理：
     * <ul>
     *   <li>全角空格（U+3000）→ 半角空格</li>
     *   <li>连续多个空格 → 单个空格</li>
     *   <li>首尾空格 → 去除</li>
     * </ul>
     * 注意：不改变原始磁盘文件，只清洗 VfsFile 中的 fileName / remotePath，
     * 使后续 URI 构建和路径拼接不会因特殊字符报错。
     *
     * @param name 原始文件名
     * @return 清洗后的文件名
     */
    public static String sanitizeFileName(String name) {
        if (name == null || name.isBlank()) return name;
        // 全角空格 → 半角空格
        String cleaned = name.replace('　', ' ');
        // 全角冒号 → 半角冒号
        cleaned = cleaned.replace('：', ':');
        // 全角括号 → 半角括号
        cleaned = cleaned.replace('（', '(').replace('）', ')');
        // 连续空格 → 单个空格
        cleaned = cleaned.replaceAll(" +", " ");
        // 首尾空格
        cleaned = cleaned.trim();
        return cleaned;
    }

    /**
     * ★ D-1 修复：生成唯一的封面文件名。
     * <p>
     * 晋江封面 URL 格式：https://www.jjwxc.net/novelimage.php?novelid=4804974
     * 如果 URL 包含 novelid 参数，生成 cover-{novelId}.png
     * 否则从 URL 路径提取文件名，或使用 cover.jpg 作为 fallback
     *
     * @param coverUrl 封面 URL
     * @return 唯一的封面文件名
     */
    public static String generateUniqueCoverFileName(String coverUrl) {
        if (coverUrl == null || coverUrl.isBlank()) return "cover.jpg";

        // PHP URL 特殊处理：从 query string 提取 novelid
        if (coverUrl.contains(".php?")) {
            String novelId = extractQueryParam(coverUrl, "novelid");
            if (novelId != null && !novelId.isBlank()) {
                return "cover-" + novelId + ".png";
            }
            String id = extractQueryParam(coverUrl, "id");
            if (id != null && !id.isBlank()) {
                return "cover-" + id + ".png";
            }
        }

        // 从 URL 路径提取文件名
        String path = coverUrl.contains("?") ? coverUrl.substring(0, coverUrl.indexOf("?")) : coverUrl;
        int lastSlash = path.lastIndexOf('/');
        if (lastSlash >= 0 && lastSlash < path.length() - 1) {
            String fromPath = path.substring(lastSlash + 1);
            if (fromPath.contains(".") && !fromPath.endsWith("/")) {
                return fromPath;
            }
        }

        // Fallback
        return "cover.jpg";
    }

    /**
     * 从 URL 的 query string 中提取指定参数的值。
     */
    public static String extractQueryParam(String url, String paramName) {
        int queryStart = url.indexOf('?');
        if (queryStart < 0) return null;
        String query = url.substring(queryStart + 1);
        for (String param : query.split("&")) {
            int eq = param.indexOf('=');
            if (eq > 0 && paramName.equals(param.substring(0, eq))) {
                return URLDecoder.decode(param.substring(eq + 1), StandardCharsets.UTF_8);
            }
        }
        return null;
    }
}
