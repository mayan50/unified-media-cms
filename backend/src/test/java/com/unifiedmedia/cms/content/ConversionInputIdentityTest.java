package com.unifiedmedia.cms.content;

import com.unifiedmedia.cms.pipeline.core.*;
import com.unifiedmedia.cms.pipeline.payload.*;
import org.junit.jupiter.api.Test;
import java.util.List;
import java.util.Map;
import static org.assertj.core.api.Assertions.*;

class ConversionInputIdentityTest {
    @Test void addingReplacingAndRemovingCoverInvalidateConversion() {
        var metadata=ResolvedMetadata.of(Map.of());
        String absent=ConversionInputIdentity.epub(hash,chapters("第一章"),metadata,null);
        String covered=ConversionInputIdentity.epub(hash,chapters("第一章"),metadata,"b".repeat(64));
        assertThat(covered).isNotEqualTo(absent)
                .isNotEqualTo(ConversionInputIdentity.epub(hash,chapters("第一章"),metadata,"c".repeat(64)));
        assertThat(ConversionInputIdentity.epub(hash,chapters("第一章"),metadata,"b".repeat(64))).isEqualTo(covered);
    }
    private final String hash="a".repeat(64);
    private ChapterCatalog chapters(String title) {
        return ChapterCatalog.of(hash,List.of(new ChapterInfo(title,1,0,null)),false);
    }
    @Test void metadataOrderAndAutomationLocksDoNotChangeContentIdentity() {
        var a=ResolvedMetadata.of(Map.of("title",FieldValue.of("书名",Confidence.HIGH),"author",FieldValue.of("作者",Confidence.HIGH)));
        var b=ResolvedMetadata.of(Map.of("author",new FieldValue("作者",Confidence.LOW,"https://example.invalid",true),
                "title",new FieldValue("书名",Confidence.LOW,null,true)));
        assertThat(ConversionInputIdentity.epub(hash,chapters("第一章"),a)).isEqualTo(ConversionInputIdentity.epub(hash,chapters("第一章"),b));
    }
    @Test void consumedMetadataBodyAndChaptersEachInvalidateTheCachedConversion() {
        var base=ResolvedMetadata.of(Map.of("title",FieldValue.of("书名",Confidence.HIGH)));
        String original=ConversionInputIdentity.epub(hash,chapters("第一章"),base);
        for(String field:List.of("title","author","summary","language","publisher","publishedDate","isbn","translator")) {
            var changed=new java.util.HashMap<>(base.fields());changed.put(field,FieldValue.of("新的值",Confidence.HIGH));
            assertThat(ConversionInputIdentity.epub(hash,chapters("第一章"),ResolvedMetadata.of(changed))).isNotEqualTo(original);
        }
        assertThat(ConversionInputIdentity.epub("b".repeat(64),chapters("第一章"),base)).isNotEqualTo(original);
        assertThat(ConversionInputIdentity.epub(hash,chapters("新的章节标题"),base)).isNotEqualTo(original);
    }
}
