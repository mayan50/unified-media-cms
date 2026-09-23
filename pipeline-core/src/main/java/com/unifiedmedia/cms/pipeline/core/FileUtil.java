package com.unifiedmedia.cms.pipeline.core;

import lombok.extern.slf4j.Slf4j;

import java.io.IOException;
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
}
