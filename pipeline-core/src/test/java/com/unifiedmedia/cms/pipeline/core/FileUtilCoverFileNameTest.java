package com.unifiedmedia.cms.pipeline.core;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

/**
 * D-1 修复：FileUtil.generateUniqueCoverFileName() 单元测试。
 * <p>
 * 验证封面文件名唯一化逻辑，避免不同资产的封面互相覆盖。
 */
class FileUtilCoverFileNameTest {

    @Nested
    @DisplayName("generateUniqueCoverFileName")
    class GenerateUniqueCoverFileName {

        @Test
        @DisplayName("晋江 PHP URL → cover-{novelId}.png")
        void jjwxcPhpUrl() {
            String url = "https://www.jjwxc.net/novelimage.php?novelid=4804974&coverid=123";
            assertEquals("cover-4804974.png", FileUtil.generateUniqueCoverFileName(url));
        }

        @Test
        @DisplayName("晋江 PHP URL 无 novelid → cover-{id}.png")
        void phpUrlWithId() {
            String url = "https://example.com/image.php?id=56789";
            assertEquals("cover-56789.png", FileUtil.generateUniqueCoverFileName(url));
        }

        @Test
        @DisplayName("普通 JPG URL → 使用路径中的文件名")
        void normalJpgUrl() {
            String url = "https://img.doubanio.com/view/subject/l/public/s12345.jpg";
            assertEquals("s12345.jpg", FileUtil.generateUniqueCoverFileName(url));
        }

        @Test
        @DisplayName("普通 PNG URL → 使用路径中的文件名")
        void normalPngUrl() {
            String url = "https://example.com/covers/my-book-cover.png";
            assertEquals("my-book-cover.png", FileUtil.generateUniqueCoverFileName(url));
        }

        @Test
        @DisplayName("null → cover.jpg")
        void nullUrl() {
            assertEquals("cover.jpg", FileUtil.generateUniqueCoverFileName(null));
        }

        @Test
        @DisplayName("blank → cover.jpg")
        void blankUrl() {
            assertEquals("cover.jpg", FileUtil.generateUniqueCoverFileName("  "));
        }

        @Test
        @DisplayName("URL 无扩展名 → cover.jpg")
        void noExtensionUrl() {
            String url = "https://example.com/api/cover/123";
            assertEquals("cover.jpg", FileUtil.generateUniqueCoverFileName(url));
        }

        @Test
        @DisplayName("不同 novelId 生成不同文件名（不互相覆盖）")
        void differentNovelIdsGenerateDifferentNames() {
            String url1 = "https://www.jjwxc.net/novelimage.php?novelid=4804974";
            String url2 = "https://www.jjwxc.net/novelimage.php?novelid=3676002";
            assertNotEquals(
                    FileUtil.generateUniqueCoverFileName(url1),
                    FileUtil.generateUniqueCoverFileName(url2),
                    "Different novelIds should generate different filenames");
        }
    }

    @Nested
    @DisplayName("extractQueryParam")
    class ExtractQueryParam {

        @Test
        @DisplayName("提取 novelid")
        void extractNovelId() {
            String url = "https://www.jjwxc.net/novelimage.php?novelid=4804974&coverid=123";
            assertEquals("4804974", FileUtil.extractQueryParam(url, "novelid"));
        }

        @Test
        @DisplayName("提取 coverid")
        void extractCoverId() {
            String url = "https://www.jjwxc.net/novelimage.php?novelid=4804974&coverid=123";
            assertEquals("123", FileUtil.extractQueryParam(url, "coverid"));
        }

        @Test
        @DisplayName("参数不存在 → null")
        void paramNotFound() {
            String url = "https://example.com/image.php?id=123";
            assertNull(FileUtil.extractQueryParam(url, "novelid"));
        }

        @Test
        @DisplayName("无 query string → null")
        void noQueryString() {
            String url = "https://example.com/image.jpg";
            assertNull(FileUtil.extractQueryParam(url, "id"));
        }
    }
}