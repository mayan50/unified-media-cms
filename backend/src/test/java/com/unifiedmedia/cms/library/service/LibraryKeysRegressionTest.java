package com.unifiedmedia.cms.library.service;

import org.junit.jupiter.api.Test;

import java.util.HashSet;
import java.util.Set;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 返工 S3 回归：长名称 formalLocator 碰撞。
 * 审查反例：slug 在 120 字符处截断，pdf/epub 两个版本组前缀完全相同，
 * 截断后 formalLocator 一致，清单互相覆盖。现口径：可读 slug 只承担可读性，
 * 完整身份哈希区分量保证不同作品/版本组路径必然不同。
 */
class LibraryKeysRegressionTest {

    private static String repeat(char ch, int count) {
        return String.valueOf(ch).repeat(count);
    }

    @Test
    void longGroupKeysSharing120CharPrefixStillProduceDistinctManifestPaths() {
        String commonPrefix = "星海游侠".repeat(30); // 120 个字符，slug 截断点恰好落在这里
        String workKey = commonPrefix + "-作品";
        String pdfGroup = workKey + "/" + commonPrefix + "-pdf";
        String epubGroup = workKey + "/" + commonPrefix + "-epub";
        // 防御性断言：两个 groupKey 的 slug 前 120 字符确实相同（复现审查前提）。
        assertThat(LibraryKeys.slug(pdfGroup).substring(0, 120))
                .isEqualTo(LibraryKeys.slug(epubGroup).substring(0, 120));

        String pdfPath = LibraryKeys.manifestRelativePath(workKey, pdfGroup);
        String epubPath = LibraryKeys.manifestRelativePath(workKey, epubGroup);
        assertThat(pdfPath).isNotEqualTo(epubPath);

        // 封面路径同样必须隔离。
        assertThat(LibraryKeys.coverRelativePath(workKey, pdfGroup, "jpg"))
                .isNotEqualTo(LibraryKeys.coverRelativePath(workKey, epubGroup, "jpg"));
    }

    @Test
    void longWorkKeysDivergingAfter120CharsProduceDistinctWorkSegments() {
        String base = repeat('长', 130);
        String workA = base + "甲";
        String workB = base + "乙";
        String groupKey = "same-group";
        String pathA = LibraryKeys.manifestRelativePath(workA, workA + "/" + groupKey);
        String pathB = LibraryKeys.manifestRelativePath(workB, workB + "/" + groupKey);
        assertThat(pathA).isNotEqualTo(pathB);
    }

    @Test
    void pathsAreStableAndNoAbsoluteOrUnsafeSegments() {
        String workKey = "作品/名称 with spaces";
        String groupKey = workKey + "/10卷PDF";
        String first = LibraryKeys.manifestRelativePath(workKey, groupKey);
        String second = LibraryKeys.manifestRelativePath(workKey, groupKey);
        assertThat(first).isEqualTo(second);
        assertThat(first).startsWith("manifests/").endsWith(".manifest.json");
        for (String segment : first.split("/")) {
            assertThat(segment).doesNotContain("..").doesNotContain("\\");
        }
    }

    @Test
    void manyLongNamesNeverCollide() {
        String common = "同名长前缀".repeat(25); // 125 字符
        Set<String> paths = new HashSet<>();
        for (int i = 0; i < 50; i++) {
            String groupKey = common + "/载体" + i;
            paths.add(LibraryKeys.manifestRelativePath(common + "-作", groupKey));
        }
        assertThat(paths).hasSize(50);
    }

    // ------------------------------------------------------------ 二轮返工 A1

    @Test
    void sharedFormalRootSameWorkInDifferentLibrariesProducesDistinctNamespacedPaths() {
        UUID libraryA = UUID.randomUUID();
        UUID libraryB = UUID.randomUUID();
        String workKey = "共同作品";
        String groupKey = workKey + "/txt";

        String pathA = LibraryKeys.manifestRelativePath(libraryA, "独立库A", workKey, groupKey);
        String pathB = LibraryKeys.manifestRelativePath(libraryB, "独立库B", workKey, groupKey);
        // 同作品/同组键只因为库不同就必须分址，共享正式根不会互覆盖。
        assertThat(pathA).isNotEqualTo(pathB);
        assertThat(pathA).startsWith("manifests/").endsWith(".manifest.json");
        assertThat(pathB).startsWith("manifests/").endsWith(".manifest.json");
        assertThat(LibraryKeys.libraryNamespace(libraryA, "独立库A"))
                .isNotEqualTo(LibraryKeys.libraryNamespace(libraryB, "独立库B"));
        // 封面同口径隔离。
        assertThat(LibraryKeys.coverRelativePath(libraryA, "独立库A", workKey, groupKey, "jpg"))
                .isNotEqualTo(LibraryKeys.coverRelativePath(libraryB, "独立库B", workKey, groupKey, "jpg"));
    }

    @Test
    void namespaceIsStableAcrossRestartsAndContainsNoUnsafeSegments() {
        UUID libraryId = UUID.randomUUID();
        String first = LibraryKeys.manifestRelativePath(libraryId, "某库", "作品", "作品/txt");
        String second = LibraryKeys.manifestRelativePath(libraryId, "某库", "作品", "作品/txt");
        // 只依赖持久库 ID 与库名，无进程内状态：重复推导逐字节一致（重启等价）。
        assertThat(first).isEqualTo(second);
        for (String segment : first.split("/")) {
            assertThat(segment).doesNotContain("..").doesNotContain("\\");
        }
    }

    @Test
    void portableCorePathRemainsUnnamespacedForCrossLibraryRestore() {
        // 可携带核心路径保持不含库段：恢复侧 list() 递归扫描与旧测试口径不变。
        String portable = LibraryKeys.manifestRelativePath("作品", "作品/txt");
        assertThat(portable.split("/")).hasSize(3);
        UUID libraryId = UUID.randomUUID();
        String namespaced = LibraryKeys.manifestRelativePath(libraryId, "某库", "作品", "作品/txt");
        assertThat(namespaced.split("/")).hasSize(4);
        assertThat(namespaced).endsWith(portable.substring("manifests/".length()));
    }
}
