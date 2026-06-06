package com.unifiedmedia.cms.controller;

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
    public List<StorageRouting> list() {
        return routingRepository.findAll();
    }

    @GetMapping("/{id}")
    public StorageRouting get(@PathVariable UUID id) {
        return routingRepository.findById(id)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND,
                        "路由规则不存在: " + id));
    }

    @PostMapping
    @Transactional
    public StorageRouting create(@RequestBody StorageRouting routing) {
        validate(routing);
        routing.setId(null);
        StorageRouting saved = routingRepository.save(routing);
        routingService.refreshCache();
        log.info("[StorageRouting] Created: {}", saved.getId());
        return saved;
    }

    @PutMapping("/{id}")
    @Transactional
    public StorageRouting update(@PathVariable UUID id, @RequestBody StorageRouting routing) {
        routingRepository.findById(id)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND,
                        "路由规则不存在: " + id));
        validate(routing);
        routing.setId(id);
        StorageRouting saved = routingRepository.save(routing);
        routingService.refreshCache();
        log.info("[StorageRouting] Updated: {}", id);
        return saved;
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
    }
}
