package com.unifiedmedia.cms.controller;

import com.unifiedmedia.cms.library.dto.LibraryViews.DefaultLocalRootView;
import com.unifiedmedia.cms.library.dto.LibraryViews.DirectoryView;
import com.unifiedmedia.cms.library.dto.LibraryViews.GroupSummary;
import com.unifiedmedia.cms.library.dto.LibraryViews.LibraryView;
import com.unifiedmedia.cms.library.service.CollectionMetadataService;
import com.unifiedmedia.cms.library.service.CollectionQueryService;
import com.unifiedmedia.cms.library.service.MediaLibraryService;
import org.springframework.http.HttpStatus;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.*;

import java.util.*;

/**
 * 资源库设置、目录登记、策略切换、缓存淘汰与库范围浏览。
 * 返工 S4：所有响应均为只读 DTO，不再把 JPA 实体直接序列化给前端。
 */
@RestController
@RequestMapping("/api/libraries")
@RequiredArgsConstructor
public class MediaLibraryController {

    private final com.unifiedmedia.cms.library.service.LibraryMaintenanceExecution maintenance;
    private final MediaLibraryService libraryService;
    private final CollectionQueryService queryService;
    private final CollectionMetadataService metadataService;

    @GetMapping
    public List<LibraryView> list() {
        return libraryService.listLibraryViews();
    }

    /**
     * U4：新建库本地资料根的服务器侧建议（每库唯一、位于部署受控基目录下）。
     * 纯只读端点，不创建目录、不改配置；提交创建时仍走全部既有硬校验。
     */
    @GetMapping("/default-local-root")
    public DefaultLocalRootView defaultLocalRoot(@RequestParam(required = false) String name) {
        return libraryService.proposeDefaultLocalRoot(name);
    }

    @PostMapping
    public LibraryView create(@RequestBody Map<String, Object> body) {
        return libraryService.toLibraryView(libraryService.createWithContentRoot(
                str(body, "name"),
                stringList(body.get("allowedMediaTypes")),
                map(body.get("settings")),
                str(body, "retention") == null ? "LONG_TERM" : str(body, "retention"),
                uuid(body.get("formalMetadataNodeId")),
                str(body, "formalMetadataRoot"),
                str(body, "localMetadataRoot"),uuid(body.get("contentStorageNodeId")),str(body,"contentRoot"),
                str(body,"contentDisplayPath")));
    }

    @GetMapping("/{id}")
    public Map<String, Object> get(@PathVariable UUID id) {
        var library = libraryService.require(id);
        List<DirectoryView> directories = libraryService.directories(id).stream()
                .map(libraryService::toDirectoryView).toList();
        return Map.of("library", libraryService.toLibraryView(library), "directories", directories);
    }

    @PostMapping("/{id}/directories")
    public DirectoryView addDirectory(@PathVariable UUID id, @RequestBody Map<String, Object> body) {
        return libraryService.toDirectoryView(libraryService.addDirectory(id, uuid(body.get("storageNodeId")),
                str(body, "rootPath"), str(body, "role"), str(body, "displayName")));
    }

    /**
     * 内容目录可读名回填（2026-11-21 定案）：前端浏览解析出云端面包屑名链后写回，
     * 历史库存量补齐与目录改名同步共用；只认路径形态（以 / 开头），库名冒充会被拒。
     */
    @PutMapping("/{id}/directories/{directoryId}/display-name")
    public DirectoryView updateDirectoryDisplayName(@PathVariable UUID id, @PathVariable UUID directoryId,
                                                   @RequestBody Map<String, Object> body) {
        return libraryService.toDirectoryView(libraryService.updateDirectoryDisplayName(id, directoryId, str(body, "displayPath")));
    }

    @PutMapping("/{id}/settings")
    public LibraryView updateSettings(@PathVariable UUID id, @RequestBody Map<String, Object> body) {
        return libraryService.toLibraryView(libraryService.updateSettings(
                id, map(body.get("settings") == null ? body : body.get("settings"))));
    }

    @PostMapping("/{id}/policy-switch")
    public LibraryView policySwitch(@PathVariable UUID id, @RequestBody Map<String, Object> body) {
        return libraryService.toLibraryView(metadataService.switchRetentionPolicy(id, str(body, "retention"),
                uuid(body.get("formalMetadataNodeId")), str(body, "formalMetadataRoot")));
    }

    /**
     * 更改正式资料位置：只影响后续写入。既有资料保留在原位置继续读写，
     * 不复制历史清单/封面、不删除旧目录；不传位置表示后续写入回到系统默认安排。
     */
    @PostMapping("/{id}/formal-location")
    public LibraryView updateFormalLocation(@PathVariable UUID id, @RequestBody Map<String, Object> body) {
        return libraryService.toLibraryView(metadataService.updateFormalLocation(id,
                uuid(body.get("formalMetadataNodeId")), str(body, "formalMetadataRoot")));
    }

    /** 持久化优先级排列顺序；请求体 {"order":[库ID...]}，必须恰好包含当前全部库。 */
    /** 删除空资源库：库内仍有版本组时拒绝；物理文件从不触碰（详见服务层注释）。 */
    @DeleteMapping("/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void delete(@PathVariable UUID id) {
        libraryService.deleteLibrary(id);
    }

    @PostMapping("/reorder")
    public List<LibraryView> reorder(@RequestBody Map<String, Object> body) {
        return libraryService.toLibraryViews(libraryService.reorder(uuidList(body.get("order"))));
    }

    @GetMapping("/{id}/groups")
    public List<GroupSummary> groups(@PathVariable UUID id,
                                     @RequestParam(required = false) String type) {
        return queryService.browse(id, blankToNull(type));
    }

    /** 全部库聚合浏览（只读视图，不共享可变资料）。 */
    @GetMapping("/groups/all")
    public List<GroupSummary> allGroups(@RequestParam(required = false) String type) {
        return queryService.browse(null, blankToNull(type));
    }

    @PostMapping("/{id}/scan")
    public Map<String,Object> scan(@PathVariable UUID id) {
        return maintenance.submit(id,"SCAN_LIBRARY",null,List.of());
    }

    @PostMapping("/{id}/evict")
    public Map<String, Object> evict(@PathVariable UUID id) {
        return maintenance.submit(id, "EVICT", null, List.of());
    }

    @SuppressWarnings("unchecked")
    private static List<String> stringList(Object value) {
        return value instanceof List<?> list ? list.stream().map(String::valueOf).toList() : List.of();
    }

    private static List<UUID> uuidList(Object value) {
        if (!(value instanceof List<?> list)) throw new IllegalArgumentException("缺少排列顺序列表");
        return list.stream().map(MediaLibraryController::uuid).toList();
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> map(Object value) {
        return value instanceof Map<?, ?> m ? (Map<String, Object>) m : new HashMap<>();
    }

    private static String str(Map<String, Object> body, String key) {
        Object v = body.get(key);
        return v == null || v.toString().isBlank() ? null : v.toString();
    }

    private static UUID uuid(Object value) {
        if (value == null || value.toString().isBlank()) return null;
        return UUID.fromString(value.toString());
    }

    private static String blankToNull(String value) {
        return value == null || value.isBlank() ? null : value;
    }
}
