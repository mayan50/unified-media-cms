package com.unifiedmedia.cms.service;
import com.unifiedmedia.cms.dto.TemplateResponse;
import com.unifiedmedia.cms.entity.Template;
import com.unifiedmedia.cms.repository.TemplateRepository;
import com.unifiedmedia.cms.security.SensitiveConfigSanitizer;
import org.junit.jupiter.api.Test;
import java.time.LocalDateTime;
import java.util.*;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

class TemplateServiceTest {
    final TemplateRepository repository=mock(TemplateRepository.class);
    final SensitiveConfigSanitizer sanitizer=mock(SensitiveConfigSanitizer.class);
    final TemplateService service=new TemplateService(repository,sanitizer);
    @Test
    void readsAlwaysUseSanitizedGraph() {
        UUID id = UUID.randomUUID();
        var raw = validGraph("plaintext-must-not-return");
        var safe = validGraph(SensitiveConfigSanitizer.MASK);
        Template template = template(id, "模板A", raw);
        when(repository.findAll()).thenReturn(List.of(template));
        when(repository.findById(id)).thenReturn(Optional.of(template));
        when(sanitizer.sanitizeGraph(raw)).thenReturn(safe);

        assertThat(service.listTemplates()).singleElement()
                .extracting(TemplateResponse::graphDefinition).isEqualTo(
                        com.unifiedmedia.cms.pipeline.graph.GraphCodecs.toMap(safe));
        assertThat(service.getTemplate(id).orElseThrow().graphDefinition()).isEqualTo(
                com.unifiedmedia.cms.pipeline.graph.GraphCodecs.toMap(safe));
        assertThat(nodeConfig(raw).get("cookie")).isEqualTo("plaintext-must-not-return");
    }


    @Test void historicalReadFiltersInvalidLayoutWithoutWriting() {
        var raw=validGraph("private");var safe=validGraph(SensitiveConfigSanitizer.MASK);
        var record=template(UUID.randomUUID(),"history",raw);
        record.setEditorLayout(Map.of("n1",Map.of("x",1,"y",2),"removed",Map.of("x",3,"y",4)));
        when(repository.findById(record.getId())).thenReturn(Optional.of(record));
        when(sanitizer.sanitizeGraph(raw)).thenReturn(safe);
        assertThat(service.getTemplate(record.getId()).orElseThrow().editorLayout())
                .containsOnlyKeys("n1");
        verify(repository,never()).save(any());
        assertThat(record.getEditorLayout()).containsKey("removed");
    }
    @Test void missingHistoricalRecordDoesNotInvokeSanitizer() {
        assertThat(service.getTemplate(UUID.randomUUID())).isEmpty();verifyNoInteractions(sanitizer);
    }
    private Template template(UUID id, String name, com.unifiedmedia.cms.pipeline.graph.GraphDefinitionV2 graph) {
        return Template.builder()
                .id(id)
                .createdAt(LocalDateTime.of(2026, 1, 1, 0, 0))
                .updatedAt(LocalDateTime.of(2026, 1, 2, 0, 0))
                .name(name)
                .graphDefinition(com.unifiedmedia.cms.pipeline.graph.GraphCodecs.toMap(graph))
                .isDefault(false)
                .build();
    }

    /** GRAPH-01B：V2 类型化图（Registry 未含这些节点 — 编译测试不在本测试覆盖范围）。 */
    private com.unifiedmedia.cms.pipeline.graph.GraphDefinitionV2 validGraph(Object cookie) {
        Map<String, Object> config = new LinkedHashMap<>();
        config.put("cookie", cookie);
        var first = new com.unifiedmedia.cms.pipeline.graph.GraphNodeV2("n1", "TplSrcNode", config);
        var second = new com.unifiedmedia.cms.pipeline.graph.GraphNodeV2("n2", "TplSinkNode", new LinkedHashMap<>());
        return new com.unifiedmedia.cms.pipeline.graph.GraphDefinitionV2(2,
                List.of(first, second),
                List.of(new com.unifiedmedia.cms.pipeline.graph.GraphEdgeV2(
                        "e1", "n1", "out_value", "n2", "in_value")));
    }

    private Map<String, Object> nodeConfig(com.unifiedmedia.cms.pipeline.graph.GraphDefinitionV2 graph) {
        return new LinkedHashMap<>(graph.nodes().get(0).config());
    }
}
