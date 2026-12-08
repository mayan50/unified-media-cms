package com.unifiedmedia.cms.library;

import com.unifiedmedia.cms.library.service.CollectionGroupingHeuristic;
import com.unifiedmedia.cms.library.service.CollectionGroupingHeuristic.DiscoveredFile;
import com.unifiedmedia.cms.library.service.CollectionGroupingHeuristic.DiscoveredGroup;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/** 分组口径：目录结构＋编号证据；同作品三载体独立成组，不按扩展名猜合并。 */
class CollectionGroupingHeuristicTest {

    private final CollectionGroupingHeuristic heuristic = new CollectionGroupingHeuristic();

    private DiscoveredFile f(String relative, String name) {
        return new DiscoveredFile(relative, "/media/" + relative, name, 10L, "hash-" + relative, "local");
    }

    @Test
    void sameComicThreeCarriersBecomeThreeIndependentGroups() {
        List<DiscoveredFile> files = new java.util.ArrayList<>();
        for (int i = 1; i <= 50; i++) files.add(f("星海游侠/50章ZIP/第%02d章.zip".formatted(i), "第%02d章.zip".formatted(i)));
        for (int i = 1; i <= 10; i++) files.add(f("星海游侠/10卷PDF/第%d卷.pdf".formatted(i), "第%d卷.pdf".formatted(i)));
        files.add(f("星海游侠/上下册EPUB/上册.epub", "上册.epub"));
        files.add(f("星海游侠/上下册EPUB/下册.epub", "下册.epub"));

        List<DiscoveredGroup> groups = heuristic.group(files);

        assertThat(groups).hasSize(3);
        DiscoveredGroup chapters = groups.stream().filter(g -> g.organizationMode().equals("CHAPTERS")).findFirst().orElseThrow();
        DiscoveredGroup volumes = groups.stream().filter(g -> g.organizationMode().equals("VOLUMES")).findFirst().orElseThrow();
        DiscoveredGroup omnibus = groups.stream().filter(g -> g.organizationMode().equals("OMNIBUS")).findFirst().orElseThrow();

        assertThat(chapters.members()).hasSize(50);
        assertThat(chapters.members().get(0).position()).isZero();
        assertThat(chapters.members().get(49).coverage()).containsEntry("chapter", 50);
        assertThat(volumes.members()).hasSize(10);
        assertThat(volumes.members().get(9).coverage()).containsEntry("volume", 10);
        assertThat(omnibus.members()).hasSize(2);
        assertThat(omnibus.members().get(0).coverage()).containsEntry("fascicle", "上");
        assertThat(omnibus.members().get(1).coverage()).containsEntry("fascicle", "下");
        // 同 workKey 但 groupKey 三者不同——永不自动合并。
        assertThat(groups.stream().map(DiscoveredGroup::groupKey).distinct()).hasSize(3);
        assertThat(groups.stream().map(DiscoveredGroup::workKey).distinct()).hasSize(1);
        assertThat(groups).allMatch(g -> g.mediaType().equals("COMIC"));
    }

    @Test
    void singleFileNovelIsSingleOrganizationAndBookType() {
        DiscoveredGroup group = heuristic.group(List.of(f("孤城落日/孤城落日.txt", "孤城落日.txt"))).get(0);
        assertThat(group.organizationMode()).isEqualTo("SINGLE");
        assertThat(group.mediaType()).isEqualTo("BOOK");
    }

    @Test
    void traitsCaptureWatermarkIncompletenessAndUnverifiedQualityClaim() {
        List<DiscoveredGroup> groups = heuristic.group(List.of(
                f("荒野遗章 不完整/卷PDF/第1卷 水印.pdf", "第1卷 水印.pdf"),
                f("荒野遗章 不完整/卷PDF/第2卷 高清.pdf", "第2卷 高清.pdf")));
        DiscoveredGroup group = groups.get(0);
        assertThat(group.members().get(0).traits()).containsEntry("watermark", true);
        assertThat(group.members().get(1).traits()).containsEntry("qualityClaim", "高清")
                .containsEntry("qualityEvidence", false);
    }

    @Test
    void sameFolderNameDifferentRootsStayDistinctByFullKey() {
        List<DiscoveredGroup> groups = heuristic.group(List.of(
                f("同名异事/正文.txt", "正文.txt"),
                f("同名异事/正文.pdf", "正文.pdf")));
        // 载体族不同 → 两个独立组，不按名称强合并。
        assertThat(groups).hasSize(2);
    }
}
