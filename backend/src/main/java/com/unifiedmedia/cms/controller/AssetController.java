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

    @GetMapping
    public List<AssetDTO> list() {
        return assetService.getAllAssets().stream()
                .map(AssetDTO::fromEntity)
                .toList();
    }

    @GetMapping("/summaries")
    public List<AssetSummaryDTO> listSummaries() {
        return assetService.getAllAssetSummaries();
    }

    @GetMapping("/{id}")
    public ResponseEntity<AssetDTO> get(@PathVariable UUID id) {
        return assetService.getAsset(id)
                .map(asset -> ResponseEntity.ok(AssetDTO.fromEntity(asset)))
                .orElse(ResponseEntity.notFound().build());
    }

    @GetMapping("/{id}/detail")
    public AssetDetailResponse getDetail(@PathVariable UUID id) {
        return assetService.getAssetDetail(id);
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

    @PutMapping("/{id}/full")
    public AssetUpdateResponse updateFull(@PathVariable UUID id, @RequestBody AssetUpdateFullRequest body) {
        return assetService.updateAssetFullTyped(id, body);
    }

    @DeleteMapping("/{id}")
    public ResponseEntity<Void> delete(@PathVariable UUID id) {
        assetService.deleteAsset(id);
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
        int deleted = assetService.batchDeleteAssets(uuids);
        return ResponseEntity.ok(new BatchDeleteResponse(deleted));
    }
}
