package com.unifiedmedia.cms.pipeline.core;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/**
 * 人工资料采用 HTTP 报文反序列化回归：Jackson 对 JSON 中显式 null / 缺省的对象字段
 * 会以 null 调用 Bean setter（AssetDraft#setAliases 为合并语义）。
 * 缺省别名的采用报文曾因此在合并集合时 NPE，被全局异常处理成 HTTP 500。
 */
class ScraperSearchResultAdoptionRoundTripTest {

    private final ObjectMapper mapper = new ObjectMapper();

    @Test
    void payloadWithoutAliasesDeserializesInsteadOfThrowingNullPointer() throws Exception {
        String payload = """
                {"source":"fixture","externalId":"x1","externalUrl":"https://example.test/x1",
                 "assetDraft":{"title":"API已采用"},"detailDraft":{"publisher":"示例出版社"}}
                """;
        var result = mapper.readValue(payload, ScraperSearchResult.class);
        assertEquals("API已采用", result.getAssetDraft().getTitle());
        assertNull(result.getAssetDraft().getAliases());
        // 先收到 null（缺省字段往返），再收到真实别名：合并语义仍然生效
        result.getAssetDraft().setAliases(List.of("别名甲"));
        assertEquals(List.of("别名甲"), result.getAssetDraft().getAliases());
    }

    @Test
    void explicitNullAliasesAndEmptyDetailRoundTripSafely() throws Exception {
        String payload = """
                {"source":"fixture","assetDraft":{"title":"空别名","aliases":null},
                 "detailDraft":null,"extraData":null,"warnings":null}
                """;
        var result = assertDoesNotThrow(() -> mapper.readValue(payload, ScraperSearchResult.class));
        assertNull(result.getAssetDraft().getAliases());
        assertNull(result.getDetailDraft());
    }
}
