package com.unifiedmedia.cms.service;

import com.unifiedmedia.cms.dto.AssetSummaryDTO;
import org.junit.jupiter.api.Test;
import java.util.*;
import static org.assertj.core.api.Assertions.*;

class RelatedWorksTest {
    private AssetSummaryDTO book(String title) {return AssetSummaryDTO.builder().id(UUID.randomUUID()).title(title).mediaType("BOOK").build();}
    @Test void exactAuthorAndSeriesWorkWithoutAnyTagsAndRetainEvidence() {
        var source=book("来源");source.setAuthorNames(List.of("蓝_汐"));source.setSeriesName("共同系列");
        var author=book("作者作品");author.setAuthorNames(List.of("蓝_汐"));author.setAuthors("蓝_汐");author.setCoverProxyUrl("/managed-cover");
        var series=book("系列作品");series.setSeriesName("共同系列");
        var result=RelatedWorks.match(source,List.of(author,source,series),10);
        assertThat(result).extracting(r->r.getId()).containsExactly(series.getId(),author.getId());
        assertThat(result.get(0).getReasons()).singleElement().satisfies(r->{assertThat(r.kind()).isEqualTo("SERIES");assertThat(r.value()).isEqualTo("共同系列");});
        assertThat(result.get(1).getCoverProxyUrl()).isEqualTo("/managed-cover");
        assertThat(result.get(1).getAuthors()).isEqualTo("蓝_汐");
    }
    @Test void excludeSelfOtherMediaNoEvidenceAndUnrelatedNames() {
        var source=book("共同书名");source.setAuthorNames(List.of("作者"));source.setTagNames(List.of("青梅竹马"));
        var video=book("跨类型");video.setMediaType("VIDEO");video.setTagNames(List.of("青梅竹马"));
        var similarName=book("同名但没有关联");similarName.setAuthorNames(List.of("作者二"));
        var shared=book("关联书");shared.setTagNames(List.of("青梅竹马"));
        assertThat(RelatedWorks.match(source,List.of(video,source,similarName,shared),10)).extracting(r->r.getId()).containsExactly(shared.getId());
    }
    @Test void overlapRanksDeterministicallyWithoutCountingDuplicateOrEmptyLabels() {
        var source=book("来源");source.setCategoryNames(List.of("文学"));source.setTagNames(List.of("成长", "治愈"));
        var a=book("A");a.setTagNames(List.of("成长", "成长", "", " "));
        var b=book("B");b.setCategoryNames(List.of("文学"));b.setTagNames(List.of("治愈"));
        var c=book("C");c.setTagNames(List.of("成长"));
        assertThat(RelatedWorks.match(source,List.of(c,a,b),10)).extracting(r->r.getTitle()).containsExactly("B","A","C");
        assertThat(RelatedWorks.match(source,List.of(b,c,a),2)).extracting(r->r.getTitle()).containsExactly("B","A");
        assertThat(RelatedWorks.match(source,List.of(a),0)).isEmpty();
        assertThat(RelatedWorks.match(source,List.of(a),-1)).isEmpty();
    }
    @Test void unknownAuthorsNeverCreateAnAssociation() {
        var source=book("来源");source.setAuthorNames(List.of("佚名"));var candidate=book("未知作品");candidate.setAuthorNames(List.of("佚名"));
        assertThat(RelatedWorks.match(source,List.of(candidate),10)).isEmpty();
    }
}
