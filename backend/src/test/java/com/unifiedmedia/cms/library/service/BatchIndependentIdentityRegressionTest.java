package com.unifiedmedia.cms.library.service;

import com.unifiedmedia.cms.library.service.CollectionGroupingHeuristic.DiscoveredFile;
import com.unifiedmedia.cms.library.service.CollectionGroupingHeuristic.DiscoveredGroup;
import com.unifiedmedia.cms.library.service.EmbeddedIdentityExtractor.ContentIdentity;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 二轮返工 A4 回归：作品归属不得依赖“本批恰好发现几个新题名”。
 * 规则口径：单文件自身带强内嵌身份时，身份直接决定作品（不再要求同目录先凑齐两个不同强题名）；
 * 同强题名的多文件仍合法同组（章/卷/合订不被机械拆成每文件一作品）；证据不足者维持目录线索并与强身份分离。
 */
class BatchIndependentIdentityRegressionTest {

    private final CollectionGroupingHeuristic heuristic = new CollectionGroupingHeuristic();

    private DiscoveredFile file(String relativePath) {
        String name = relativePath.substring(relativePath.lastIndexOf('/') + 1);
        return new DiscoveredFile(relativePath, "/samples/" + relativePath, name, 16L,
                "sha-" + relativePath, "local");
    }

    private ContentIdentity strong(String title, String confidence) {
        return new ContentIdentity(title, null, confidence, "unit-identity");
    }

    private static Set<String> workKeys(List<DiscoveredGroup> groups) {
        return groups.stream().map(DiscoveredGroup::workKey).collect(Collectors.toSet());
    }

    @Test
    void singleNewFileWithStrongIdentityIsAttributedToContentInsteadOfFolder() {
        DiscoveredFile only = file("混合合集/一册.txt");
        Map<String, ContentIdentity> ids = Map.of(
                only.relativePath(), strong("独立作品甲", "MEDIUM"));

        List<DiscoveredGroup> groups = heuristic.group(List.of(only), ids);

        assertThat(groups).hasSize(1);
        assertThat(groups.get(0).workKey()).isEqualTo(LibraryKeys.slug("独立作品甲"));
        assertThat(groups.get(0).identityBasis()).isEqualTo("CONTENT_EMBEDDED");
        // 反例否定：单批只有一个新题名时，不得退回目录名认定作品。
        assertThat(groups.get(0).workKey()).isNotEqualTo(LibraryKeys.slug("混合合集"));
    }

    @Test
    void oneBatchAndSplitBatchesProduceIdenticalWorkAttribution() {
        DiscoveredFile first = file("混合合集/甲.txt");
        DiscoveredFile second = file("混合合集/乙.txt");
        Map<String, ContentIdentity> ids = Map.of(
                first.relativePath(), strong("独立作品甲", "HIGH"),
                second.relativePath(), strong("独立作品乙", "HIGH"));

        // 对照：一次导入两个文件。
        Set<String> oneBatchWorks = workKeys(heuristic.group(List.of(first, second), ids));
        // 增量：分两批，每批只看到自己那一个新文件（执行器会先剔除已登记 hash）。
        Set<String> splitBatchWorks = new java.util.HashSet<>();
        splitBatchWorks.addAll(workKeys(heuristic.group(List.of(first), Map.of(first.relativePath(), ids.get(first.relativePath())))));
        splitBatchWorks.addAll(workKeys(heuristic.group(List.of(second), Map.of(second.relativePath(), ids.get(second.relativePath())))));

        assertThat(splitBatchWorks).isEqualTo(oneBatchWorks);
        assertThat(oneBatchWorks).containsExactlyInAnyOrder(
                LibraryKeys.slug("独立作品甲"), LibraryKeys.slug("独立作品乙"));
    }

    @Test
    void filesSharingOneStrongTitleStayInSameChapterGroup() {
        DiscoveredFile c1 = file("长篇连载/第01章 起始.txt");
        DiscoveredFile c2 = file("长篇连载/第02章 风起.txt");
        ContentIdentity shared = strong("长篇连载正传", "MEDIUM");

        List<DiscoveredGroup> groups = heuristic.group(List.of(c1, c2),
                Map.of(c1.relativePath(), shared, c2.relativePath(), shared));

        assertThat(groups).hasSize(1);
        DiscoveredGroup group = groups.get(0);
        assertThat(group.workKey()).isEqualTo(LibraryKeys.slug("长篇连载正传"));
        assertThat(group.members()).hasSize(2);
        assertThat(group.organizationMode()).isEqualTo("CHAPTERS");
    }

    @Test
    void comicChapterArchiveWithoutEmbeddedIdentityKeepsOneComicGroup() {
        List<DiscoveredFile> chapters = new ArrayList<>();
        for (int i = 1; i <= 3; i++) {
            chapters.add(file("漫画周刊/第%02d话.cbz".formatted(i)));
        }
        List<DiscoveredGroup> groups = heuristic.group(chapters, Map.of());

        assertThat(groups).hasSize(1);
        DiscoveredGroup group = groups.get(0);
        assertThat(group.mediaType()).isEqualTo("COMIC");
        assertThat(group.organizationMode()).isEqualTo("CHAPTERS");
        assertThat(group.members()).hasSize(3);
    }

    @Test
    void strongIdentityFileAndEvidenceFreeFileDoNotSilentlyMerge() {
        DiscoveredFile confident = file("混合合集/正文.txt");
        DiscoveredFile uncertain = file("混合合集/附录.pdf");
        Map<String, ContentIdentity> ids = Map.of(
                confident.relativePath(), strong("独立作品甲", "HIGH"),
                uncertain.relativePath(), new ContentIdentity("模糊猜测", null, "LOW", "pdf-scan"));

        List<DiscoveredGroup> groups = heuristic.group(List.of(confident, uncertain), ids);

        assertThat(groups).hasSize(2);
        assertThat(groups).anySatisfy(g -> {
            assertThat(g.workKey()).isEqualTo(LibraryKeys.slug("独立作品甲"));
            assertThat(g.identityBasis()).isEqualTo("CONTENT_EMBEDDED");
        });
        // 证据不足者维持目录线索，与强身份文件分离待核对，不被吞并也不被臆造题名。
        assertThat(groups).anySatisfy(g -> {
            assertThat(g.workKey()).isEqualTo(LibraryKeys.slug("混合合集"));
            assertThat(g.identityBasis()).isEqualTo("DIRECTORY_CLUE");
        });
    }
}
