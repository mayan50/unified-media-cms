package com.unifiedmedia.cms.service;

import com.unifiedmedia.cms.dto.TemplateResponse;
import com.unifiedmedia.cms.entity.Template;
import com.unifiedmedia.cms.repository.TemplateRepository;
import com.unifiedmedia.cms.security.SensitiveConfigSanitizer;
import com.unifiedmedia.cms.pipeline.graph.GraphCodecs;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

@Slf4j
@Service
@RequiredArgsConstructor
public class TemplateService {

    private final TemplateRepository templateRepository;
    private final SensitiveConfigSanitizer sanitizer;

    @Transactional(readOnly = true)
    public List<TemplateResponse> listTemplates() {
        return templateRepository.findAll().stream().map(this::toResponse).toList();
    }

    @Transactional(readOnly = true)
    public Optional<TemplateResponse> getTemplate(UUID id) {
        return templateRepository.findById(id).map(this::toResponse);
    }

    @Transactional
    public void deleteTemplate(UUID id) {
        templateRepository.deleteById(id);
    }

    private TemplateResponse toResponse(Template template) {
        // 服务端脱敏：Graph V2 → sanitized Graph V2 → raw Map DTO（唯一 Codec 边界）
        var graph = GraphCodecs.parseMap(template.getGraphDefinition());
        var sanitized = sanitizer.sanitizeGraph(graph);
        return TemplateResponse.from(template, GraphCodecs.toMap(sanitized),
                sanitizeEditorLayout(template.getEditorLayout(), graph));
    }

    // ================================================================
    // GRAPH-01B.1：编辑器布局（templates.editor_layout）
    //   只接受 节点ID → {x: 有限数字, y: 有限数字}；上限 256 项；key 长度限制。
    //   不接受任何其他键/嵌套结构（配置与密钥绝不在此通道持久化）。
    //   非法坐标整体丢弃；已删除节点的坐标单独过滤，绝不持久化孤儿坐标。
    // ================================================================
    private Map<String, Object> sanitizeEditorLayout(Map<String, Object> raw,
            com.unifiedmedia.cms.pipeline.graph.GraphDefinitionV2 graph) {
        if (raw == null || raw.isEmpty()) return null;
        if (raw.size() > 256) return null;
        var nodeIds = graph.nodes().stream().map(com.unifiedmedia.cms.pipeline.graph.GraphNodeV2::id)
                .collect(java.util.stream.Collectors.toSet());
        Map<String, Object> clean = new LinkedHashMap<>();
        for (var e : raw.entrySet()) {
            String nodeId = e.getKey();
            if (nodeId == null || nodeId.isBlank() || nodeId.length() > 128) return null;
            if (!nodeIds.contains(nodeId)) continue;
            if (!(e.getValue() instanceof Map<?, ?> pos)) return null;
            Object x = pos.get("x");
            Object y = pos.get("y");
            if (!(x instanceof Number xn) || !(y instanceof Number yn)) return null;
            if (!Double.isFinite(xn.doubleValue()) || !Double.isFinite(yn.doubleValue())) return null;
            if (Math.abs(xn.doubleValue()) > 1_000_000 || Math.abs(yn.doubleValue()) > 1_000_000) return null;
            Map<String, Object> p = new LinkedHashMap<>();
            p.put("x", xn.doubleValue());
            p.put("y", yn.doubleValue());
            clean.put(nodeId, p);
        }
        return clean.isEmpty() ? null : clean;
    }
}
