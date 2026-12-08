package com.unifiedmedia.cms.library;

import com.unifiedmedia.cms.library.service.CollectionGroupingHeuristic;
import com.unifiedmedia.cms.library.service.CollectionGroupingHeuristic.DiscoveredFile;
import com.unifiedmedia.cms.library.service.CollectionGroupingHeuristic.DiscoveredGroup;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/** 中文数字编号与系列卷册排序（第一卷/第二卷…不得退化为无编号合订）。 */
class HeuristicNumberingTest {

    private final CollectionGroupingHeuristic heuristic = new CollectionGroupingHeuristic();

    private DiscoveredFile f(String path) {
        String name = path.substring(path.lastIndexOf('/') + 1);
        return new DiscoveredFile(path, "/media/" + path, name, 1L, "h-" + path, "local");
    }

    @Test
    void chineseNumeralVolumesAreOrdered() {
        DiscoveredGroup group = heuristic.group(List.of(
                f("长河彼岸/卷/长河彼岸 第一卷.txt"),
                f("长河彼岸/卷/长河彼岸 第二卷.txt"),
                f("长河彼岸/卷/长河彼岸 第三卷.txt"))).get(0);
        assertThat(group.organizationMode()).isEqualTo("VOLUMES");
        assertThat(group.members()).hasSize(3);
        assertThat(group.members().get(0).coverage()).containsEntry("volume", 1);
        assertThat(group.members().get(2).coverage()).containsEntry("volume", 3);
        assertThat(group.members()).extracting(m -> m.position()).containsExactly(0, 1, 2);
    }

    @Test
    void chineseNumeralParserCoverage() {
        assertThat(CollectionGroupingHeuristic.parseChineseNumber("一")).isEqualTo(1);
        assertThat(CollectionGroupingHeuristic.parseChineseNumber("十")).isEqualTo(10);
        assertThat(CollectionGroupingHeuristic.parseChineseNumber("十二")).isEqualTo(12);
        assertThat(CollectionGroupingHeuristic.parseChineseNumber("二十")).isEqualTo(20);
        assertThat(CollectionGroupingHeuristic.parseChineseNumber("三十五")).isEqualTo(35);
        assertThat(CollectionGroupingHeuristic.parseChineseNumber("百")).isNull();
    }
}
