package com.unifiedmedia.cms.service;

import org.junit.jupiter.api.Test;
import java.util.Map;
import static org.assertj.core.api.Assertions.*;

class OutputPathRendererTest {
    final OutputPathRenderer paths=com.unifiedmedia.cms.support.PathRenderingTestSupport.renderer();
    @Test void unicodeAndAdvancedConditionsUseOneGrammar() {
        var vars=Map.<String,Object>of("asset",Map.of("title","中文书名","author","作者甲"));
        assertThat(paths.render("{{ asset.author }}/{{ asset.title }}",vars)).isEqualTo("作者甲/中文书名");
        assertThat(paths.render("{% if asset.author %}{{ asset.author }}/{% endif %}{{ asset.title }}",vars))
                .isEqualTo("作者甲/中文书名");
    }
    @Test void unknownVariablesAndUnsafeResultsFailWithoutRevealingInput() {
        for (String template:java.util.List.of("{{ secret_missing }}","/outside","../outside","a/../b","a\\b","{{ x }}"))
            assertThatThrownBy(()->paths.render(template,Map.of("x","fixture-sensitive\nvalue")))
                    .hasMessage("输出路径规则无效或缺少必要字段").hasMessageNotContaining(template);
    }
    @Test void pathValuesAreNotHtmlEscapedAndMetadataIsProjectedOnce() {
        var draft=new com.unifiedmedia.cms.pipeline.core.AssetDraft();draft.setTitle("书名 & 副标题");draft.addCreator(com.unifiedmedia.cms.pipeline.core.CreatorRole.AUTHOR,"作者/甲");
        var detail=new com.unifiedmedia.cms.pipeline.core.BookDetailDraft();detail.setPublisher("出版社乙");
        var asset=OutputPathContext.asset(draft,detail,java.util.UUID.randomUUID());
        assertThat(paths.render("{{ asset.author }}/{{ asset.title }}/{{ asset.publisher }}",Map.of("asset",asset)))
                .isEqualTo("作者-甲/书名 & 副标题/出版社乙");
    }
    @Test void longMetadataIsBoundedButRawOverlongTemplateSegmentsAreRejected() {
        var draft=new com.unifiedmedia.cms.pipeline.core.AssetDraft();draft.setTitle("中文📖".repeat(100));
        draft.addCreator(com.unifiedmedia.cms.pipeline.core.CreatorRole.AUTHOR,"作者甲");
        var asset=OutputPathContext.asset(draft,null,java.util.UUID.randomUUID());
        String result=paths.render("{{ asset.author }}/{{ asset.title }}",Map.of("asset",asset));
        assertThat(result.split("/")[1].getBytes(java.nio.charset.StandardCharsets.UTF_8).length).isLessThanOrEqualTo(240);
        assertThat(result).startsWith("作者甲/中文📖").doesNotContain("�");
        assertThatThrownBy(()->paths.render("中文".repeat(200),Map.of()))
                .hasMessage("输出路径规则无效或缺少必要字段");
    }
}
