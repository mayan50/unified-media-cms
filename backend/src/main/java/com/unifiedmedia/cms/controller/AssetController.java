package com.unifiedmedia.cms.controller;

import com.unifiedmedia.cms.dto.AssetDetailResponse;
import com.unifiedmedia.cms.dto.AssetRecommendation;
import com.unifiedmedia.cms.dto.AssetSummaryDto;
import com.unifiedmedia.cms.dto.AssetUpdateFullRequest;
import com.unifiedmedia.cms.entity.Asset;
import com.unifiedmedia.cms.entity.AssetFile;
import com.unifiedmedia.cms.service.AssetService;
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

    @GetMapping
    public List<Asset> list() {
        return assetService.getAllAssets();
    }

    @GetMapping("/summaries")
    public List<AssetSummaryDto> listSummaries() {
        return assetService.getAllAssetSummaries();
    }

    @GetMapping("/{id}")
    public ResponseEntity<Asset> get(@PathVariable UUID id) {
        return assetService.getAsset(id)
                .map(ResponseEntity::ok)
                .orElse(ResponseEntity.notFound().build());
    }

    @GetMapping("/{id}/detail")
    public ResponseEntity<AssetDetailResponse> getDetail(@PathVariable UUID id) {
        try {
            return ResponseEntity.ok(assetService.getAssetDetail(id));
        } catch (IllegalArgumentException e) {
            return ResponseEntity.notFound().build();
        }
    }

    @GetMapping("/{id}/recommendations")
    public ResponseEntity<List<AssetRecommendation>> getRecommendations(
            @PathVariable UUID id,
            @RequestParam(defaultValue = "10") int limit) {
        try {
            return ResponseEntity.ok(assetService.getRecommendations(id, limit));
        } catch (IllegalArgumentException e) {
            return ResponseEntity.notFound().build();
        }
    }

    @GetMapping("/{id}/files")
    public List<AssetFile> getFiles(@PathVariable UUID id) {
        return assetService.getAssetFiles(id);
    }

    @PutMapping("/{id}")
    public Asset update(@PathVariable UUID id, @RequestBody Map<String, Object> body) {
        return assetService.updateAsset(id, body);
    }

    @PutMapping("/{id}/full")
    public Map<String, Object> updateFull(@PathVariable UUID id, @RequestBody AssetUpdateFullRequest body) {
        return assetService.updateAssetFull(id, body);
    }

    @DeleteMapping("/{id}")
    public ResponseEntity<Void> delete(@PathVariable UUID id) {
        assetService.deleteAsset(id);
        return ResponseEntity.noContent().build();
    }

    @PostMapping("/batch-delete")
    public ResponseEntity<Map<String, Object>> batchDelete(@RequestBody Map<String, Object> body) {
        @SuppressWarnings("unchecked")
        List<String> ids = (List<String>) body.get("ids");
        if (ids == null || ids.isEmpty()) {
            return ResponseEntity.badRequest().body(Map.of("error", "ids 不能为空"));
        }
        int deleted = assetService.batchDeleteAssets(ids.stream().map(UUID::fromString).toList());
        return ResponseEntity.ok(Map.of("deleted", deleted));
    }
}