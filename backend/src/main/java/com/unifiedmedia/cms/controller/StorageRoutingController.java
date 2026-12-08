package com.unifiedmedia.cms.controller;

import com.unifiedmedia.cms.dto.StorageRoutingDTO;
import com.unifiedmedia.cms.entity.StorageNode;
import com.unifiedmedia.cms.entity.StorageRouting;
import com.unifiedmedia.cms.repository.StorageNodeRepository;
import com.unifiedmedia.cms.repository.StorageRoutingRepository;
import com.unifiedmedia.cms.service.StorageRoutingService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpStatus;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;

/**
 * 存储路由规则 CRUD API。
 */
@Slf4j
@RestController
@RequestMapping("/api/storage-routings")
@RequiredArgsConstructor
public class StorageRoutingController {

    private final StorageRoutingRepository routingRepository;
    private final com.unifiedmedia.cms.repository.MediaLibraryRepository libraries;
    private final StorageNodeRepository storageNodeRepository;
    private final StorageRoutingService routingService;
    private final com.unifiedmedia.cms.service.RoutingTemplateAssistant assistant;

    @GetMapping
    public List<StorageRoutingDTO> list() {
        return routingRepository.findAll().stream()
                .map(StorageRoutingDTO::fromEntity)
                .toList();
    }

    @GetMapping("/{id}")
    public StorageRoutingDTO get(@PathVariable UUID id) {
        StorageRouting routing = routingRepository.findById(id)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND,
                        "路由规则不存在: " + id));
        return StorageRoutingDTO.fromEntity(routing);
    }

    @PostMapping
    @Transactional
    public StorageRoutingDTO create(@RequestBody Map<String, Object> body) {
        StorageRouting routing = new StorageRouting();
        applyBody(routing, body);
        validate(routing);
        StorageRouting saved = routingRepository.save(routing);
        routingService.refreshCache();
        log.info("[StorageRouting] Created: {}", saved.getId());
        return StorageRoutingDTO.fromEntity(saved);
    }

    @PutMapping("/{id}")
    @Transactional
    public StorageRoutingDTO update(@PathVariable UUID id, @RequestBody Map<String, Object> body) {
        StorageRouting routing = routingRepository.findById(id)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND,
                        "路由规则不存在: " + id));
        applyBody(routing, body);
        validate(routing);
        StorageRouting saved = routingRepository.save(routing);
        routingService.refreshCache();
        log.info("[StorageRouting] Updated: {}", id);
        return StorageRoutingDTO.fromEntity(saved);
    }

    @DeleteMapping("/{id}")
    @Transactional
    public void delete(@PathVariable UUID id) {
        if (!routingRepository.existsById(id)) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "路由规则不存在: " + id);
        }
        routingRepository.deleteById(id);
        routingService.refreshCache();
        log.info("[StorageRouting] Deleted: {}", id);
    }

    @GetMapping("/variables")
    public List<Map<String,String>> variables() {
        return com.unifiedmedia.cms.service.OutputPathContext.variableCatalog();
    }

    @GetMapping("/assistant-models")
    public List<com.unifiedmedia.cms.service.RoutingTemplateAssistant.ModelChoice> assistantModels() { return assistant.models(); }

    public record GenerateTemplate(String model, String requirement, String mediaCategory) {}
    @PostMapping("/generate-template")
    public com.unifiedmedia.cms.service.RoutingTemplateAssistant.Draft generate(@RequestBody GenerateTemplate body) {
        return assistant.generate(body.model(),body.requirement(),body.mediaCategory()==null?"BOOK":body.mediaCategory());
    }
    @ExceptionHandler(com.unifiedmedia.cms.pipeline.spi.AiCapabilityException.class)
    public org.springframework.http.ResponseEntity<Map<String,String>> aiFailure(com.unifiedmedia.cms.pipeline.spi.AiCapabilityException error) {
        return org.springframework.http.ResponseEntity.status(HttpStatus.BAD_GATEWAY).body(Map.of("code","AI_CAPABILITY_"+error.code(),
                "message","AI生成未完成（"+error.code()+"），请检查模型配置或稍后重试；本次不会自动重发"));
    }

    @PostMapping("/preview")
    public Map<String,Object> preview(@RequestBody Map<String,Object> body) {
        String type=Objects.toString(body.get("mediaCategory"),"BOOK");
        UUID libraryId=body.get("libraryId")==null?null:UUID.fromString(body.get("libraryId").toString());
        String template=body.get("pathTemplate")==null
                ? StorageRoutingService.selectTemplate(routingService.snapshotRules(libraryId),libraryId,type)
                :body.get("pathTemplate").toString();
        if (!body.containsKey("title") && !body.containsKey("fileName"))
            return Map.of("relativePath",routingService.renderRelative(template,com.unifiedmedia.cms.service.OutputPathContext.sample(type)),"template",template);
        Map<String,Object> values=new java.util.LinkedHashMap<>();
        values.put("title",Objects.toString(body.get("title"),"示例作品"));
        values.put("author",Objects.toString(body.get("author"),"示例作者"));
        values.put("series",Objects.toString(body.get("series"),""));values.put("mediaType",type);
        values.put("year",Objects.toString(body.get("year"),""));
        values.put("tags",body.getOrDefault("tags",List.of()));values.put("categories",body.getOrDefault("categories",List.of()));
        Map<String,Object> book=Map.of("publisher",Objects.toString(body.get("publisher"),""),"language","", "series",values.get("series"),"seriesNumber","");
        Map<String,Object> comic=Map.of("volume",Objects.toString(body.get("volume"),""),"chapter",Objects.toString(body.get("chapter"),""),"organization","","group","");
        String path=routingService.renderRelative(template,com.unifiedmedia.cms.service.OutputPathContext.variables(values,
                Objects.toString(body.get("fileName"),"正文.txt"),book,comic));
        return Map.of("relativePath",path,"template",template);
    }

    /**
     * 从请求 body 中提取字段，手动映射到 StorageRouting 实体。
     * 支持 primaryNodeId（UUID 字符串）或 primaryNode.id 两种前端传值方式。
     */
    @SuppressWarnings("unchecked")
    private void applyBody(StorageRouting routing, Map<String, Object> body) {
        routing.setMediaCategory((String) body.get("mediaCategory"));
        routing.setAttachmentRole(body.get("attachmentRole") == null ? "ALL" : (String)body.get("attachmentRole"));
        routing.setLibraryId(body.get("libraryId") == null || body.get("libraryId").toString().isBlank()
                ? null : UUID.fromString(body.get("libraryId").toString()));
        routing.setPathTemplate((String) body.get("pathTemplate"));
        if (body.containsKey("outputDirectory")) routing.setOutputDirectory((String) body.get("outputDirectory"));
        routing.setPriority(body.get("priority") instanceof Number n ? n.intValue() : 0);

        // 解析 primaryNodeId — 前端传 primaryNodeId 或 primaryNode.id
        UUID nodeId = null;
        Object primaryNodeId = body.get("primaryNodeId");
        if (primaryNodeId instanceof String s) {
            nodeId = UUID.fromString(s);
        } else if (body.get("primaryNode") instanceof Map<?, ?> nodeMap) {
            Object nid = nodeMap.get("id");
            if (nid instanceof String s) nodeId = UUID.fromString(s);
        }
        if (nodeId != null) {
            StorageNode nodeRef = storageNodeRepository.getReferenceById(nodeId);
            routing.setPrimaryNode(nodeRef);
        }
    }

    private void validate(StorageRouting routing) {
        if (routing.getMediaCategory() == null || routing.getMediaCategory().isBlank())
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "mediaCategory 不能为空");
        if (!"ALL".equals(routing.getMediaCategory())) {
            try { com.unifiedmedia.cms.pipeline.core.MediaCategory.valueOf(routing.getMediaCategory()); }
            catch (IllegalArgumentException invalid) { throw new ResponseStatusException(HttpStatus.BAD_REQUEST,"未知资源类型"); }
        }
        if (routing.getAttachmentRole() == null || routing.getAttachmentRole().isBlank())
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "attachmentRole 不能为空");
        if (routing.getLibraryId()!=null && !libraries.existsById(routing.getLibraryId()))
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,"所选资源库不存在");
        boolean duplicate=routingRepository.findAll().stream().anyMatch(r ->
                Objects.equals(r.getLibraryId(),routing.getLibraryId())
                && Objects.equals(r.getMediaCategory(),routing.getMediaCategory())
                && Objects.equals(r.getAttachmentRole(),routing.getAttachmentRole())
                && !Objects.equals(r.getId(),routing.getId()));
        if (duplicate) throw new ResponseStatusException(HttpStatus.CONFLICT,"相同范围和类型的规则已存在，请编辑现有规则");
        // New path rules need no destination. Retained legacy locations are not rewritten.
        if (routing.getPrimaryNode()!=null && !storageNodeRepository.existsById(routing.getPrimaryNode().getId()))
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,"存储节点不存在");
        if (routing.getPathTemplate() == null || routing.getPathTemplate().isBlank())
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "pathTemplate 不能为空");
        if (routing.getPathTemplate().contains(".."))
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "pathTemplate 不能包含路径遍历 (..)");
        // Validate with the same renderer before storing a rule, rather than after
        // identification/scraping has consumed time or model calls.
        preview(Map.of("pathTemplate",routing.getPathTemplate(),"mediaCategory",
                "ALL".equals(routing.getMediaCategory()) ? "BOOK" : routing.getMediaCategory()));
    }
}
