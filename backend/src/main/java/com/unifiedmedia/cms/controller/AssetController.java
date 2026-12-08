package com.unifiedmedia.cms.controller;

import com.unifiedmedia.cms.dto.*;
import com.unifiedmedia.cms.service.AssetService;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.util.List;
import java.util.Map;
import java.util.UUID;

@RestController
@RequestMapping("/api/assets")
@RequiredArgsConstructor
public class AssetController {

    private final AssetService assetService;
    private final com.unifiedmedia.cms.service.LibraryQueryService libraryQueries;
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.unifiedmedia.cms.service.AssetBatchOperationsService batchOperations;

    @GetMapping("/query")
    public com.unifiedmedia.cms.service.LibraryQueryService.Page query(
            @RequestParam(defaultValue="") String q,@RequestParam(required=false) List<String> categories,
            @RequestParam(required=false) List<String> tags,@RequestParam(required=false) String author,
            @RequestParam(required=false) String type,@RequestParam(required=false) String completion,
            @RequestParam(required=false) String reading,@RequestParam(required=false) String sort,
            @RequestParam(required=false) String direction,@RequestParam(defaultValue="0") int page,
            @RequestParam(defaultValue="30") int size,@RequestParam(required=false) List<UUID> ids,
            @RequestParam(required=false) UUID library,
            @RequestParam(required=false) String format,@RequestParam(required=false) List<String> missing) {
        return libraryQueries.search(new com.unifiedmedia.cms.service.LibraryQueryService.Query(q,categories,tags,author,type,completion,reading,sort,direction,page,size,ids,library),format,missing);
    }
    @GetMapping("/facets")
    public com.unifiedmedia.cms.service.LibraryQueryService.Facets facets(@RequestParam(required=false) String type,
            @RequestParam(required=false) UUID library){return libraryQueries.facets(type,library);}

    @GetMapping
    public List<AssetDTO> list() {
        return assetService.getAllAssetOverviews();
    }

    @GetMapping("/summaries")
    public List<AssetSummaryDTO> listSummaries() {
        return assetService.getAllAssetSummaries();
    }

    @GetMapping("/{id}")
    public ResponseEntity<AssetDTO> get(@PathVariable UUID id) {
        // RF-2 边界：LibraryHome.getAssetOverview 走此端点；DTO 映射移入服务读事务，
        // 修复 open-in-view=false 下懒加载 tags/categories 的 500（修前证据 cc-rf-fix-20261111）。
        return assetService.getAssetOverview(id)
                .map(ResponseEntity::ok)
                .orElse(ResponseEntity.notFound().build());
    }

    @GetMapping("/{id}/detail")
    public AssetDetailResponse getDetail(@PathVariable UUID id,@RequestParam(required=false) UUID contentVersionId) {
        return assetService.getAssetDetail(id,contentVersionId);
    }

    @GetMapping("/{id}/recommendations")
    public List<AssetRecommendation> getRecommendations(
            @PathVariable UUID id,
            @RequestParam(defaultValue = "10") int limit) {
        return assetService.getRecommendations(id, limit);
    }

    @GetMapping("/{id}/files")
    public List<AssetFileDTO> getFiles(@PathVariable UUID id) {
        return assetService.getAssetFiles(id).stream()
                .map(AssetFileDTO::fromEntity)
                .toList();
    }

    /** PLUGIN-03C 四.2：全本自动化锁切换 —— 仅阻止流水线自动修改，人工不受限。 */
    @PutMapping("/{id}/automation-lock")
    public ResponseEntity<?> setAutomationLock(@PathVariable UUID id,
                                               @RequestBody Map<String, Object> body) {
        Object enabled = body.get("enabled");
        if (!(enabled instanceof Boolean b)) {
            return ResponseEntity.badRequest().body(Map.of(
                    "error", "Bad Request", "message", "enabled 必须为布尔值"));
        }
        try {
            boolean value = assetService.setAutomationLocked(id, b);
            return ResponseEntity.ok(Map.of(
                    "assetId", id.toString(), "automationLocked", value,
                    "message", b
                            ? "已开启全本自动化锁：仅阻止流水线自动修改，您仍可手工编辑"
                            : "已关闭全本自动化锁：字段锁仍然生效"));
        } catch (IllegalArgumentException e) {
            return ResponseEntity.status(404).body(Map.of("error", "Not Found", "message", e.getMessage()));
        }
    }

    @PutMapping("/{id}/full")
    public AssetUpdateResponse updateFull(@PathVariable UUID id, @RequestBody AssetUpdateFullRequest body) {
        return assetService.updateAssetFullTyped(id, body);
    }

    @DeleteMapping("/{id}")
    public ResponseEntity<Void> delete(@PathVariable UUID id) {
        assetService.removeFromLibrary(id);
        return ResponseEntity.noContent().build();
    }

    @PostMapping("/batch-delete")
    public ResponseEntity<?> batchDelete(@Valid @RequestBody BatchDeleteRequest request) {
        List<UUID> uuids;
        try {
            uuids = request.getIds().stream().map(UUID::fromString).toList();
        } catch (IllegalArgumentException e) {
            return ResponseEntity.badRequest()
                    .body(Map.of("error", "Bad Request", "message", "ids 包含非法 UUID 格式"));
        }
        int deleted = assetService.batchRemoveFromLibrary(uuids);
        return ResponseEntity.ok(new BatchDeleteResponse(deleted));
    }

    @PostMapping("/batch-tags")
    public ResponseEntity<?> batchTags(@RequestBody com.unifiedmedia.cms.service.AssetBatchOperationsService.BatchTagRequest request) {
        try {
            return ResponseEntity.ok(batchOperations.batchUpdateTags(request));
        } catch (IllegalArgumentException invalid) {
            return ResponseEntity.badRequest().body(Map.of("error", "Bad Request", "message", invalid.getMessage()));
        }
    }

    // ==================== 资产合并 ====================

    /**
     * 合并预览 — 对比目标资产与源资产的所有字段，返回三栏对比数据。
     */
    @PostMapping("/merge-preview")
    public MergePreviewResponse mergePreview(@RequestBody MergeRequest request) {
        return assetService.previewMerge(request.getTargetAssetId(), request.getSourceAssetIds());
    }

    /**
     * 自动合并 — 高置信度场景（外部 ID 完全匹配），不需要用户确认。
     */
    @PostMapping("/auto-merge")
    public ResponseEntity<?> autoMerge(@RequestBody MergeRequest request) {
        assetService.autoMerge(request.getTargetAssetId(), request.getSourceAssetIds());
        return ResponseEntity.ok(Map.of("success", true));
    }

    /**
     * 手动合并 — 用户提供冲突解决方案和文件删除决策。
     */
    @PostMapping("/merge")
    public ResponseEntity<?> merge(@RequestBody MergeRequest request) {
        assetService.manualMerge(
                request.getTargetAssetId(),
                request.getSourceAssetIds(),
                request.getConflictResolutions(),
                request.getFilesToDelete(),
                request.getCollectionResolutions());
        return ResponseEntity.ok(Map.of("success", true));
    }

    /**
     * 疑似重复检测 — 查找与指定资产有相同 contentHash/外部ID 的其他资产。
     */
    @GetMapping("/{id}/duplicates")
    public ResponseEntity<?> findDuplicates(@PathVariable UUID id) {
        return ResponseEntity.ok(assetService.findDuplicates(id));
    }
}
