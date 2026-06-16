package com.unifiedmedia.cms.controller;

import com.unifiedmedia.cms.dto.PathProbeResult;
import com.unifiedmedia.cms.dto.StorageNodeRequest;
import com.unifiedmedia.cms.entity.StorageNode;
import com.unifiedmedia.cms.pipeline.core.ConnectionTestResult;
import com.unifiedmedia.cms.pipeline.core.VfsFile;
import com.unifiedmedia.cms.service.StorageService;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.util.*;

@RestController
@RequestMapping("/api/storage-nodes")
@RequiredArgsConstructor
public class StorageNodeController {

    private final StorageService storageService;

    @GetMapping
    public ResponseEntity<List<StorageNode>> listNodes() {
        return ResponseEntity.ok(storageService.getAllNodes());
    }

    @GetMapping("/{id}")
    public ResponseEntity<StorageNode> getNode(@PathVariable UUID id) {
        return ResponseEntity.ok(storageService.getNode(id));
    }

    /**
     * 获取所有存储节点的实时容量指标 + 资产分类统计。
     */
    @GetMapping("/stats")
    public ResponseEntity<List<Map<String, Object>>> getStorageNodeStats() {
        return ResponseEntity.ok(storageService.getStorageNodeStats());
    }

    @PostMapping
    public ResponseEntity<StorageNode> createNode(@Valid @RequestBody StorageNodeRequest request) {
        StorageNode node = storageService.createNode(
                request.getName(), request.getProviderType(),
                request.getConnectionConfig(), request.getIsReadonly(),
                request.getBasePath(), request.getAutoCreateBucket()
        );
        return ResponseEntity.ok(node);
    }

    @PutMapping("/{id}")
    public ResponseEntity<StorageNode> updateNode(
            @PathVariable UUID id,
            @Valid @RequestBody StorageNodeRequest request) {
        StorageNode node = storageService.updateNode(
                id, request.getName(), request.getProviderType(),
                request.getConnectionConfig(), request.getIsReadonly(),
                request.getAutoSwitchThreshold(), request.getBasePath()
        );
        return ResponseEntity.ok(node);
    }

    /**
     * 测试存储节点连通性。
     * 前端添加/编辑存储节点时调用，验证配置是否正确。
     */
    @PostMapping("/{id}/test-connection")
    public ResponseEntity<ConnectionTestResult> testConnection(@PathVariable UUID id) {
        ConnectionTestResult result = storageService.testConnection(id);
        return ResponseEntity.ok(result);
    }

    /**
     * 更新存储节点的自动切换阈值。
     */
    @PutMapping("/{id}/threshold")
    public ResponseEntity<StorageNode> updateThreshold(
            @PathVariable UUID id,
            @RequestBody Map<String, Long> body) {
        Long threshold = body.get("autoSwitchThreshold");
        if (threshold == null || threshold < 0) {
            return ResponseEntity.badRequest().build();
        }
        return ResponseEntity.ok(storageService.updateAutoSwitchThreshold(id, threshold));
    }

    /**
     * 校验新 basePath 是否可用（探针校验）。
     * 前端修改 basePath 时先调用此接口，校验通过后再调用 PUT /{id}/base-path 更新。
     */
    @PostMapping("/{id}/verify-base-path")
    public ResponseEntity<PathProbeResult> verifyBasePath(
            @PathVariable UUID id,
            @RequestBody Map<String, String> body) {
        String newBasePath = body.get("newBasePath");
        if (newBasePath == null || newBasePath.isBlank()) {
            return ResponseEntity.badRequest().body(
                    PathProbeResult.fail("", "新路径不能为空"));
        }
        PathProbeResult result = storageService.verifyBasePath(id, newBasePath);
        return ResponseEntity.ok(result);
    }

    /**
     * 更新 basePath（需先通过 verifyBasePath 校验）。
     */
    @PutMapping("/{id}/base-path")
    public ResponseEntity<StorageNode> updateBasePath(
            @PathVariable UUID id,
            @RequestBody Map<String, String> body) {
        String newBasePath = body.get("newBasePath");
        if (newBasePath == null || newBasePath.isBlank()) {
            return ResponseEntity.badRequest().build();
        }
        return ResponseEntity.ok(storageService.updateBasePath(id, newBasePath));
    }

    /**
     * 删除节点（含五条安全检查）。
     */
    @DeleteMapping("/{id}")
    public ResponseEntity<Void> deleteNode(@PathVariable UUID id) {
        storageService.deleteNode(id);
        return ResponseEntity.noContent().build();
    }

    @GetMapping("/{id}/browse")
    public ResponseEntity<List<Map<String, Object>>> browse(
            @PathVariable UUID id,
            @RequestParam(defaultValue = "/") String path) {
        List<VfsFile> files = storageService.browseNode(id, path);
        List<Map<String, Object>> entries = new ArrayList<>();
        for (VfsFile f : files) {
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("name", f.getFileName());
            item.put("is_dir", f.isDirectory());
            item.put("path", path.equals("/") ? "/" + f.getFileName() : path + "/" + f.getFileName());
            entries.add(item);
        }
        entries.sort((a, b) -> {
            boolean aDir = (boolean) a.get("is_dir");
            boolean bDir = (boolean) b.get("is_dir");
            if (aDir != bDir) return aDir ? -1 : 1;
            return ((String) a.get("name")).compareToIgnoreCase(((String) b.get("name")));
        });
        return ResponseEntity.ok(entries);
    }
}
