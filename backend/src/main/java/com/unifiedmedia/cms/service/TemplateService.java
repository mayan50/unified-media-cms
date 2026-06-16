package com.unifiedmedia.cms.service;

import com.unifiedmedia.cms.dto.TemplateRequest;
import com.unifiedmedia.cms.entity.Template;
import com.unifiedmedia.cms.repository.TemplateRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

@Slf4j
@Service
@RequiredArgsConstructor
public class TemplateService {

    private final TemplateRepository templateRepository;

    @Transactional(readOnly = true)
    public List<Template> listTemplates() {
        return templateRepository.findAll();
    }

    @Transactional(readOnly = true)
    public Optional<Template> getTemplate(UUID id) {
        return templateRepository.findById(id);
    }

    /**
     * 校验 graphPayload 的 DAG 完整性：
     * 1. 至少有 1 个节点
     * 2. 至少有 1 条边（连线）
     * 3. 所有边的 source/target 都指向存在的节点
     */
    @SuppressWarnings("unchecked")
    private void validateGraphPayload(Map<String, Object> graphPayload) {
        if (graphPayload == null || graphPayload.isEmpty()) {
            throw new IllegalArgumentException("模板不能为空，至少需要添加一个节点");
        }

        Object nodesObj = graphPayload.get("nodes");
        Object edgesObj = graphPayload.get("edges");

        if (!(nodesObj instanceof List)) {
            throw new IllegalArgumentException("模板节点格式错误：nodes 应为数组");
        }
        List<Map<String, Object>> nodes = (List<Map<String, Object>>) nodesObj;
        if (nodes.isEmpty()) {
            throw new IllegalArgumentException("模板至少需要添加一个节点");
        }

        if (!(edgesObj instanceof List)) {
            throw new IllegalArgumentException("模板连线格式错误：edges 应为数组");
        }
        List<Map<String, Object>> edges = (List<Map<String, Object>>) edgesObj;
        if (edges.isEmpty()) {
            throw new IllegalArgumentException("模板节点之间必须有连线，请将节点连接起来后再保存");
        }

        // 收集所有节点 ID
        java.util.Set<String> nodeIds = new java.util.HashSet<>();
        for (Map<String, Object> node : nodes) {
            Object id = node.get("id");
            if (id != null) nodeIds.add(id.toString());
        }

        // 校验边的 source/target 都指向存在的节点
        for (int i = 0; i < edges.size(); i++) {
            Map<String, Object> edge = edges.get(i);
            Object source = edge.get("source");
            Object target = edge.get("target");
            if (source == null || target == null) {
                throw new IllegalArgumentException("第 " + (i + 1) + " 条连线缺少 source 或 target");
            }
            if (!nodeIds.contains(source.toString())) {
                throw new IllegalArgumentException("第 " + (i + 1) + " 条连线的 source 节点不存在: " + source);
            }
            if (!nodeIds.contains(target.toString())) {
                throw new IllegalArgumentException("第 " + (i + 1) + " 条连线的 target 节点不存在: " + target);
            }
        }

        log.info("[TemplateService] Graph validation passed: {} nodes, {} edges", nodes.size(), edges.size());
    }

    @Transactional
    public Template createTemplate(TemplateRequest request) {
        validateGraphPayload(request.getGraphPayload());
        Template template = Template.builder()
                .name(request.getName())
                .description(request.getDescription())
                .graphPayload(request.getGraphPayload())
                .isDefault(request.getIsDefault() != null ? request.getIsDefault() : false)
                .build();
        return templateRepository.save(template);
    }

    @Transactional
    public Template updateTemplate(UUID id, TemplateRequest request) {
        validateGraphPayload(request.getGraphPayload());
        Template template = templateRepository.findById(id)
                .orElseThrow(() -> new IllegalArgumentException("Template not found: " + id));
        template.setName(request.getName());
        template.setDescription(request.getDescription());
        template.setGraphPayload(request.getGraphPayload());
        if (request.getIsDefault() != null) template.setIsDefault(request.getIsDefault());
        return templateRepository.save(template);
    }

    @Transactional
    public void deleteTemplate(UUID id) {
        templateRepository.deleteById(id);
    }
}
