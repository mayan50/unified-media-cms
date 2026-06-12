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
    private final StorageNodeRepository storageNodeRepository;
    private final StorageRoutingService routingService;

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
        routingRepository.findById(id)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND,
                        "路由规则不存在: " + id));
        StorageRouting routing = new StorageRouting();
        routing.setId(id);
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

    /**
     * 从请求 body 中提取字段，手动映射到 StorageRouting 实体。
     * 支持 primaryNodeId（UUID 字符串）或 primaryNode.id 两种前端传值方式。
     */
    @SuppressWarnings("unchecked")
    private void applyBody(StorageRouting routing, Map<String, Object> body) {
        routing.setMediaCategory((String) body.get("mediaCategory"));
        routing.setAttachmentRole((String) body.get("attachmentRole"));
        routing.setPathTemplate((String) body.get("pathTemplate"));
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
        if (routing.getAttachmentRole() == null || routing.getAttachmentRole().isBlank())
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "attachmentRole 不能为空");
        if (routing.getPrimaryNode() == null || routing.getPrimaryNode().getId() == null)
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "primaryNode 不能为空");
        if (!storageNodeRepository.existsById(routing.getPrimaryNode().getId()))
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "存储节点不存在: " + routing.getPrimaryNode().getId());
        if (routing.getPathTemplate() == null || routing.getPathTemplate().isBlank())
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "pathTemplate 不能为空");
        if (routing.getPathTemplate().contains(".."))
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "pathTemplate 不能包含路径遍历 (..)");
    }
}
