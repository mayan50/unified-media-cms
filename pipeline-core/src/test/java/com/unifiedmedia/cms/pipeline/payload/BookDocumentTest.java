package com.unifiedmedia.cms.pipeline.payload;

import com.unifiedmedia.cms.pipeline.core.MediaFormat;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/**
 * BookDocument 内核模型测试（PLUGIN-02B 九.1）。
 */
class BookDocumentTest {

    private static final String BODY = "第一章 开始\n这是正文。\n第二章 继续\n更多内容。";

    @Test
    @DisplayName("UTF-8 正文正常构造，统计正确")
    void utf8Construction() {
        BookDocument doc = BookDocument.utf8(MediaFormat.TXT, "book.txt", BODY);
        assertEquals(MediaFormat.TXT, doc.sourceFormat());
        assertEquals("book.txt", doc.logicalName());
        assertEquals("UTF-8", doc.charsetName());
        assertEquals(BODY, doc.content());
        assertEquals(4, doc.lineCount());
        // 非空白字符数：手动计算核对
        int expected = (int) BODY.chars().filter(c -> !Character.isWhitespace(c)).count();
        assertEquals(expected, doc.nonWhitespaceCharCount());
    }

    @Test
    @DisplayName("hash 为内容 SHA-256 小写十六进制；相同内容 hash 稳定，不同内容 hash 不同")
    void contentHash() {
        BookDocument a = BookDocument.utf8(MediaFormat.TXT, "a.txt", BODY);
        BookDocument b = BookDocument.utf8(MediaFormat.TXT, "b.txt", BODY);
        BookDocument c = BookDocument.utf8(MediaFormat.TXT, "a.txt", BODY + "差异");
        assertEquals(b.contentHash(), a.contentHash());
        assertTrue(a.contentHash().matches("[0-9a-f]{64}") && a.contentHash().length() == 64);
        assertNotEquals(c.contentHash(), a.contentHash());
        try {
            assertEquals(
                    java.util.HexFormat.of().formatHex(
                            java.security.MessageDigest.getInstance("SHA-256")
                                    .digest(BODY.getBytes(java.nio.charset.StandardCharsets.UTF_8))),
                    a.contentHash());
        } catch (java.security.NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    @Test
    @DisplayName("空正文拒绝")
    void blankContentRejected() {
        assertThrows(IllegalArgumentException.class, () -> BookDocument.utf8(MediaFormat.TXT, "a.txt", ""));
        assertThrows(IllegalArgumentException.class, () -> BookDocument.utf8(MediaFormat.TXT, "a.txt", "   \n\t "));
        assertThrows(NullPointerException.class, () -> BookDocument.utf8(MediaFormat.TXT, "a.txt", null));
    }

    @Test
    @DisplayName("非法 logicalName 拒绝：空、绝对路径、..、反斜杠、控制字符")
    void illegalLogicalNameRejected() {
        for (String bad : List.of("", "  ", "/abs/path.txt", "C:\\abs\\path.txt", "..", "a/../b.txt",
                "bad\nname", "bad\u0000name", "a\\b.txt")) {
            IllegalArgumentException ex = assertThrows(IllegalArgumentException.class,
                    () -> BookDocument.utf8(MediaFormat.TXT, bad, BODY),
                    "logicalName=" + bad + " 应被拒绝");
            assertNotNull(ex);
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"ok.txt", "第1章.txt", "My Book_2024.txt", "a-b.c", "《书名》（完结）.txt", "Café 📕.txt", "a..b.txt"})
    @DisplayName("合法 logicalName 接受")
    void legalLogicalNameAccepted(String name) {
        assertEquals(name, BookDocument.utf8(MediaFormat.TXT, name, BODY).logicalName());
    }

    @Test
    @DisplayName("控制字符正文允许存在于 content（内容由 Reader 解码决定），但派生统计仍一致")
    void contentWithControlCharsStillConsistent() {
        // \u0007 是可见控制字符但非空白 → 计入非空白字符数
        BookDocument doc = BookDocument.utf8(MediaFormat.TXT, "a.txt", "abc\u0007def");
        assertEquals(7, doc.nonWhitespaceCharCount());
        assertEquals(1, doc.lineCount());
    }

    @Test
    @DisplayName("派生统计不能伪造：canonical 构造器拒绝不一致的 hash/行数/字符数")
    void derivedStatsCannotBeForged() {
        String hash;
        try {
            hash = java.util.HexFormat.of().formatHex(
                    java.security.MessageDigest.getInstance("SHA-256")
                            .digest(BODY.getBytes(java.nio.charset.StandardCharsets.UTF_8)));
        } catch (java.security.NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
        // 错误 hash
        IllegalArgumentException hashErr = assertThrows(IllegalArgumentException.class,
                () -> new BookDocument(MediaFormat.TXT, "a.txt", "UTF-8",
                        BODY, "deadbeef" + hash.substring(8), 4,
                        (int) BODY.chars().filter(c -> !Character.isWhitespace(c)).count()));
        assertTrue(hashErr.getMessage().contains("contentHash"));
        // 错误行数
        IllegalArgumentException lineErr = assertThrows(IllegalArgumentException.class,
                () -> new BookDocument(MediaFormat.TXT, "a.txt", "UTF-8",
                        BODY, hash, 99,
                        (int) BODY.chars().filter(c -> !Character.isWhitespace(c)).count()));
        assertTrue(lineErr.getMessage().contains("lineCount"));
        // 错误字符数
        IllegalArgumentException charErr = assertThrows(IllegalArgumentException.class,
                () -> new BookDocument(MediaFormat.TXT, "a.txt", "UTF-8", BODY, hash, 4, 1));
        assertTrue(charErr.getMessage().contains("nonWhitespaceCharCount"));
    }

    @Test
    @DisplayName("toString 不含正文、完整文件名或路径")
    void toStringRedacted() {
        BookDocument doc = BookDocument.utf8(MediaFormat.TXT, "secret-book-name.txt", BODY);
        String s = doc.toString();
        assertFalse(s.contains(BODY)); assertFalse(s.contains("这是"));
        assertFalse(s.contains("secret-book-name")); assertFalse(s.contains(".txt"));
        assertFalse(s.contains("/"));
    }

    @Test
    @DisplayName("非法 charsetName 拒绝（规范名称校验）")
    void illegalCharsetNameRejected() {
        assertThrows(Exception.class,
                () -> new BookDocument(MediaFormat.TXT, "a.txt", "NOT-A-CHARSET", BODY, "x", 1, 1));
    }

    @Test
    @DisplayName("hash/统计多行 CRLF 内容一致")
    void crlfConsistent() {
        String crlf = "行一\r\n行二\r\n行三";
        BookDocument doc = BookDocument.utf8(MediaFormat.TXT, "a.txt", crlf);
        // countLines 以 \n 计数：CRLF 仍为 3 行
        assertEquals(3, doc.lineCount());
        int expected = (int) crlf.chars().filter(c -> !Character.isWhitespace(c)).count();
        assertEquals(expected, doc.nonWhitespaceCharCount());
    }

    @Test
    @DisplayName("CR/LF 与 Unicode 行分隔符统一计数，补充字符按一个码点计数")
    void unicodeLineAndCodePointStats() {
        BookDocument doc = BookDocument.utf8(MediaFormat.TXT, "书📕.txt",
                "甲\r乙\n丙\r\n丁\u0085戊\u2028己\u2029庚📕");
        assertEquals(7, doc.lineCount());
        assertEquals(8, doc.nonWhitespaceCharCount());
    }

    @Test
    @DisplayName("大文本统计性能合理（防御性 sanity）")
    void largeTextStats() {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < 1000; i++) sb.append("第").append(i).append("行内容\n");
        BookDocument doc = BookDocument.utf8(MediaFormat.TXT, "big.txt", sb.toString());
        assertEquals(1001, doc.lineCount()); // 1000 个 \n + 末行
        assertEquals(64, doc.contentHash().length());
    }

    @Test
    @DisplayName("非 TXT sourceFormat 允许构造（未来 EPUB/PDF Reader 契约），本阶段 Reader 只产 TXT")
    void futureFormatsAllowedByContract() {
        // 契约层面不锁死 TXT —— Analyzer 不因格式拒绝；本阶段 Reader 只产 TXT（由 Reader 测试证明）
        BookDocument doc = BookDocument.of(MediaFormat.EPUB, "a.epub",
                StandardCharsets.UTF_8, BODY);
        assertEquals(MediaFormat.EPUB, doc.sourceFormat());
    }

    @Test
    @DisplayName("相同内容重复构造：hash 稳定（构造无随机性）")
    void repeatConstructionStable() {
        List<String> hashes = new ArrayList<>();
        for (int i = 0; i < 3; i++) {
            hashes.add(BookDocument.utf8(MediaFormat.TXT, "a.txt", BODY).contentHash());
        }
        assertEquals(1, hashes.stream().distinct().count());
    }
}
