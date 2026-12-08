package com.unifiedmedia.cms.library.service;

import com.unifiedmedia.cms.library.service.CollectionGroupingHeuristic.DiscoveredFile;
import com.unifiedmedia.cms.library.service.CollectionGroupingHeuristic.DiscoveredGroup;
import com.unifiedmedia.cms.library.service.EmbeddedIdentityExtractor.ContentIdentity;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 返工 R2 回归：目录首段不再等于作品身份。
 * 审查反例：第一层目录名直接作为 workKey，合集目录里两部不同作品被无依据合并；
 * 同名文件跨目录也被错误归并。现口径：同一合集目录出现两个及以上互不相同的强内嵌题名时，
 * 按内嵌题名拆分作品；无强内嵌证据时维持目录线索，不凭猜测合并也不凭猜测拆分。
 * 同时覆盖 R4 同类问题：11 卷顺序按编号而非字典序，第 11 卷不得落到 position=0。
 */
class CollectionGroupingHeuristicRegressionTest {

    private final CollectionGroupingHeuristic heuristic = new CollectionGroupingHeuristic();

    private DiscoveredFile file(String relativePath) {
        String name = relativePath.substring(relativePath.lastIndexOf('/') + 1);
        return new DiscoveredFile(relativePath, "/samples/" + relativePath, name, 16L,
                "sha-" + relativePath, "local");
    }

    @Test
    void multiWorkFolderSplitsOnDistinctStrongEmbeddedTitles() {
        DiscoveredFile a = file("合集目录/作品甲/第一卷.epub");
        DiscoveredFile b = file("合集目录/作品乙/第一卷.epub");
        Map<String, ContentIdentity> identities = Map.of(
                a.relativePath(), new ContentIdentity("独立作品甲", "作者甲", "HIGH", "epub-metadata"),
                b.relativePath(), new ContentIdentity("独立作品乙", "作者乙", "HIGH", "epub-metadata"));

        List<DiscoveredGroup> groups = heuristic.group(List.of(a, b), identities);

        assertThat(groups).hasSize(2);
        assertThat(groups).extracting(DiscoveredGroup::workKey).doesNotHaveDuplicates();
        assertThat(groups).allSatisfy(g -> {
            assertThat(g.identityBasis()).isEqualTo("CONTENT_EMBEDDED");
            assertThat(g.workKey()).containsAnyOf("甲", "乙");
        });
        // 审查反例的直接否定：不得再以首段目录把两者并成一个 workKey。
        assertThat(groups).noneMatch(g -> g.workKey().equals(LibraryKeys.slug("合集目录")));
    }

    @Test
    void folderWithoutStrongIdentityKeepsDirectoryClueAndDoesNotInventSplit() {
        DiscoveredFile a = file("系列合集/上册.pdf");
        DiscoveredFile b = file("系列合集/下册.pdf");
        // 只有 LOW 置信度线索，不足以拆分。
        Map<String, ContentIdentity> identities = Map.of(
                a.relativePath(), new ContentIdentity("猜测题名", null, "LOW", "pdf-text-scan"));

        List<DiscoveredGroup> groups = heuristic.group(List.of(a, b), identities);

        assertThat(groups).hasSize(1);
        assertThat(groups.get(0).identityBasis()).isEqualTo("DIRECTORY_CLUE");
        assertThat(groups.get(0).workKey()).isEqualTo(LibraryKeys.slug("系列合集"));
    }

    @Test
    void sameNamedFilesInDifferentTopFoldersNeverMerge() {
        DiscoveredFile a = file("作品甲/正文.txt");
        DiscoveredFile b = file("作品乙/正文.txt");
        List<DiscoveredGroup> groups = heuristic.group(List.of(a, b), Map.of());
        assertThat(groups).hasSize(2);
        assertThat(groups).extracting(DiscoveredGroup::workKey).doesNotHaveDuplicates();
    }

    @Test
    void elevenVolumesOrderByOrdinalSoVolumeElevenIsLastNotPositionZero() {
        List<DiscoveredFile> files = java.util.stream.IntStream.rangeClosed(1, 11)
                .mapToObj(i -> file("某长篇/卷PDF/第" + i + "卷.pdf")).toList();
        List<DiscoveredGroup> groups = heuristic.group(files, Map.of());
        assertThat(groups).hasSize(1);
        DiscoveredGroup group = groups.get(0);
        assertThat(group.members()).hasSize(11);
        // position 严格 0..10；第 11 卷（ordinal=11）必须在 position=10，绝不回到 0。
        assertThat(group.members()).extracting(CollectionGroupingHeuristic.DiscoveredMember::position)
                .containsExactly(0, 1, 2, 3, 4, 5, 6, 7, 8, 9, 10);
        var last = group.members().get(10);
        assertThat(last.position()).isEqualTo(10);
        assertThat(last.coverage()).containsEntry("volume", 11);
        assertThat(group.organizationMode()).isEqualTo("VOLUMES");
    }
}
