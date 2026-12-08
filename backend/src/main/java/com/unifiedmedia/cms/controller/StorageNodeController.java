package com.unifiedmedia.cms.controller;

import com.unifiedmedia.cms.dto.StorageNodeRequest;
import com.unifiedmedia.cms.dto.StorageNodeResponse;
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
public class StorageNodeController {

    private final StorageService storageService;
    private final com.unifiedmedia.cms.service.StorageLoginService logins;
    public StorageNodeController(StorageService storageService){this(storageService,null);}
    @org.springframework.beans.factory.annotation.Autowired
    public StorageNodeController(StorageService storageService,com.unifiedmedia.cms.service.StorageLoginService logins){this.storageService=storageService;this.logins=logins;}

    @GetMapping
    public ResponseEntity<List<StorageNodeResponse>> listNodes() {
        return ResponseEntity.ok(storageService.getAllNodeResponses());
    }

    @GetMapping("/{id}")
    public ResponseEntity<StorageNodeResponse> getNode(@PathVariable UUID id) {
        return ResponseEntity.ok(storageService.getNodeResponse(id));
    }

    /**
     * 获取所有存储节点的容量展示指标 + 资产分类统计。
     * 默认读5分钟展示缓存；refresh=true 为手动刷新，绕过 TTL 重查。
     */
    @GetMapping("/stats")
    public ResponseEntity<List<Map<String, Object>>> getStorageNodeStats(
            @RequestParam(defaultValue = "false") boolean refresh) {
        return ResponseEntity.ok(storageService.getStorageNodeStats(refresh));
    }

    /**
     * 容量展示缓存的用途/有效状态/条目数，供既有缓存管理入口展示。
     * 仅描述展示查询，不包含发布前实时探针，也不报告精确内存占用。
     */
    @GetMapping("/capacity-cache")
    public ResponseEntity<Map<String, Object>> getCapacityCacheSummary() {
        return ResponseEntity.ok(storageService.getCapacityDisplayCacheSummary());
    }

    /** 清理容量展示缓存；带 nodeId 时只失效该节点。返回清理后的概况。 */
    @DeleteMapping("/capacity-cache")
    public ResponseEntity<Map<String, Object>> clearCapacityCache(
            @RequestParam(required = false) UUID nodeId) {
        storageService.clearCapacityDisplayCache(nodeId);
        return ResponseEntity.ok(storageService.getCapacityDisplayCacheSummary());
    }

    @PostMapping
    public ResponseEntity<StorageNodeResponse> createNode(@Valid @RequestBody StorageNodeRequest request) {
        java.util.function.BiFunction<Map<String,Object>,Map<String,com.unifiedmedia.cms.security.resolve.SecretFieldUpdate>,com.unifiedmedia.cms.entity.StorageNode> save=(config,credentials)->storageService.createNode(
                request.getName(), request.getProviderType(),
                config, credentials, request.getIsReadonly(),
                request.getAutoCreateBucket(),request.getAutoSwitchThreshold()
        );
        var node=request.getLoginTicket()==null?save.apply(request.getConnectionConfig(),request.getCredentialUpdates()):logins.save(request.getLoginTicket(),request.getProviderType(),null,request.getConnectionConfig(),request.getCredentialUpdates(),save);
        return ResponseEntity.ok(storageService.toResponse(node));
    }

    @PutMapping("/{id}")
    public ResponseEntity<StorageNodeResponse> updateNode(
            @PathVariable UUID id,
            @Valid @RequestBody StorageNodeRequest request) {
        java.util.function.BiFunction<Map<String,Object>,Map<String,com.unifiedmedia.cms.security.resolve.SecretFieldUpdate>,com.unifiedmedia.cms.entity.StorageNode> save=(config,credentials)->storageService.updateNode(
                id, request.getName(), request.getProviderType(),
                config, credentials, request.getIsReadonly(),
                request.getAutoSwitchThreshold()
        );
        var node=request.getLoginTicket()==null?save.apply(request.getConnectionConfig(),request.getCredentialUpdates()):logins.save(request.getLoginTicket(),request.getProviderType(),id,request.getConnectionConfig(),request.getCredentialUpdates(),save);
        return ResponseEntity.ok(storageService.toResponse(node));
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
    public ResponseEntity<StorageNodeResponse> updateThreshold(
            @PathVariable UUID id,
            @RequestBody Map<String, Long> body) {
        Long threshold = body.get("autoSwitchThreshold");
        if (threshold == null || threshold < 0) {
            return ResponseEntity.badRequest().build();
        }
        return ResponseEntity.ok(storageService.toResponse(
                storageService.updateAutoSwitchThreshold(id, threshold)));
    }

    @DeleteMapping("/{id}")
    public ResponseEntity<Void> deleteNode(@PathVariable UUID id) {
        storageService.deleteNode(id);
        logins.cancelForNode(id);
        return ResponseEntity.noContent().build();
    }

    @GetMapping("/{id}/browse")
    public ResponseEntity<List<Map<String, Object>>> browse(
            @PathVariable UUID id,
            @RequestParam(defaultValue = "/") String path,
            @RequestParam(defaultValue = "false") boolean refresh) {
        try { return ResponseEntity.ok(entries(id, path, refresh)); }
        catch (com.unifiedmedia.cms.storage.spi.StorageProviderException tooLarge) {
            if (tooLarge.code() != com.unifiedmedia.cms.storage.spi.StorageProviderException.Code.DIRECTORY_TOO_LARGE) throw tooLarge;
            return ResponseEntity.ok(List.of());
        }
    }

    /** 大目录短路（DIRECTORY_TOO_LARGE）对老列表调用方表现为空列表；location 变体额外带回 notice 文案。 */
    private List<Map<String, Object>> entries(UUID id, String path, boolean refresh) {
        List<VfsFile> files = refresh?storageService.browseNode(id,path,true):storageService.browseNode(id,path);
        boolean local="LOCAL".equals(storageService.getNode(id).getProviderType());
        List<Map<String, Object>> entries = new ArrayList<>();
        for (VfsFile f : files) {
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("name", f.getFileName());
            item.put("is_dir", f.isDirectory());
            item.put("path", f.getRemotePath());
            boolean hidden=f.getFileName()!=null&&f.getFileName().startsWith(".");
            // Read/organize locators may resolve symlinks. Destructive operations must address
            // the actual displayed directory entry instead, so an alias never deletes its target.
            if(local) {
                var selected=java.nio.file.Path.of(path);
                var entry=(java.nio.file.Files.isDirectory(selected)?selected.resolve(f.getFileName()):selected).normalize();
                item.put("sourcePath",entry.toString());
                try { hidden|=java.nio.file.Files.isHidden(entry); }
                catch(java.io.IOException ignored) { /* Keep the name-based flag if attributes cannot be read. */ }
            }
            // Browsing stays complete; individual pickers control whether hidden entries are shown.
            item.put("hidden",hidden);
            item.put("size", f.isDirectory()?null:f.getSize());
            item.put("modifiedAt", f.getLastModifiedTime());
            entries.add(item);
        }
        entries.sort((a, b) -> {
            boolean aDir = (boolean) a.get("is_dir");
            boolean bDir = (boolean) b.get("is_dir");
            if (aDir != bDir) return aDir ? -1 : 1;
            return ((String) a.get("name")).compareToIgnoreCase(((String) b.get("name")));
        });
        return entries;
    }
    public ResponseEntity<List<Map<String,Object>>> browse(UUID id,String path){return browse(id,path,false);}
    public record DirectoryBrowse(List<Map<String,Object>> entries,List<com.unifiedmedia.cms.pipeline.core.StorageAdapter.DirectoryBreadcrumb> breadcrumbs,String notice){}
    @GetMapping(value="/{id}/browse",params="location=true")
    public ResponseEntity<DirectoryBrowse> browseDirectory(@PathVariable UUID id,@RequestParam(defaultValue="/") String path,@RequestParam(defaultValue="false") boolean refresh){
        List<Map<String,Object>> rows;String notice=null;
        try{rows=entries(id,path,refresh);}
        catch(com.unifiedmedia.cms.storage.spi.StorageProviderException tooLarge){
            if(tooLarge.code()!=com.unifiedmedia.cms.storage.spi.StorageProviderException.Code.DIRECTORY_TOO_LARGE)throw tooLarge;
            rows=List.of();notice=tooLarge.getMessage();
        }
        return ResponseEntity.ok(new DirectoryBrowse(rows,storageService.directoryBreadcrumbs(id,path),notice));
    }

    /** 目录浏览器「新建文件夹」：用户显式创建（幂等），与写入时自动建目录解耦；云盘未接入建目录 API 时 501 如实上抛。 */
    @PostMapping("/{id}/directory")
    public ResponseEntity<Map<String, Object>> createDirectory(@PathVariable UUID id, @RequestBody Map<String, String> body) {
        String canonical = storageService.createNodeDirectory(id, body.get("path"));
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("path", canonical);
        return ResponseEntity.ok(result);
    }
}
