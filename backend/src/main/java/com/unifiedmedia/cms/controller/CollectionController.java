package com.unifiedmedia.cms.controller;

import com.unifiedmedia.cms.library.dto.LibraryViews.GroupDetail;
import com.unifiedmedia.cms.library.dto.LibraryViews.GroupSummary;
import com.unifiedmedia.cms.library.manifest.CollectionManifest;
import com.unifiedmedia.cms.library.service.CollectionMetadataService;
import com.unifiedmedia.cms.library.service.CollectionQueryService;
import com.unifiedmedia.cms.library.service.LibraryMetadataEnrichmentService;
import com.unifiedmedia.cms.pipeline.core.ScraperSearchResult;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;

import java.util.*;

/** 收藏版本组：浏览、详情版本选择、资料采用/锁、重排、正式写回、清单/封面回读、刮削集成。 */
@RestController
@RequestMapping("/api/collections")
@RequiredArgsConstructor
public class CollectionController {

    private final com.unifiedmedia.cms.library.service.LibraryMaintenanceExecution maintenance;
    private final com.unifiedmedia.cms.repository.CollectionGroupRepository groups;
    private final CollectionQueryService queryService;
    private final CollectionMetadataService metadataService;
    private final LibraryMetadataEnrichmentService enrichmentService;
    private final ObjectMapper objectMapper;

    @GetMapping
    public List<GroupSummary> browse(@RequestParam(required = false) UUID libraryId,
                                     @RequestParam(required = false) String type) {
        return queryService.browse(libraryId, type == null || type.isBlank() ? null : type);
    }

    @GetMapping("/{id}")
    public GroupDetail detail(@PathVariable UUID id) {
        return queryService.detail(id);
    }

    /** 统一资产详情 → 所属收藏版本组入口：保留库与版本归属，不做同名合并。 */
    @GetMapping("/by-asset/{assetId}")
    public List<GroupSummary> byAsset(@PathVariable UUID assetId) {
        return queryService.byAsset(assetId);
    }

    @PostMapping("/{id}/adopt")
    public Map<String, Object> manualAdopt(@PathVariable UUID id, @RequestBody Map<String, Object> body) {
        @SuppressWarnings("unchecked")
        Map<String, Object> patch = body.get("patch") instanceof Map<?, ?> m
                ? (Map<String, Object>) m : Map.of();
        @SuppressWarnings("unchecked")
        List<String> addLocks = body.get("addLocks") instanceof List<?> l
                ? l.stream().map(String::valueOf).toList() : List.of();
        return metadataService.manualAdopt(id, patch, addLocks);
    }

    @PostMapping("/{id}/auto-adopt")
    public Map<String, Object> autoAdopt(@PathVariable UUID id, @RequestBody Map<String, Object> body) {
        @SuppressWarnings("unchecked")
        Map<String, Object> patch = body.get("patch") instanceof Map<?, ?> m
                ? (Map<String, Object>) m : Map.of();
        @SuppressWarnings("unchecked")
        Map<String, Object> evidence = body.get("sourceEvidence") instanceof Map<?, ?> m
                ? (Map<String, Object>) m : Map.of();
        return metadataService.automatedAdopt(id, patch, evidence);
    }

    @PostMapping("/{id}/locks")
    public Map<String, Object> locks(@PathVariable UUID id, @RequestBody Map<String, Object> body) {
        @SuppressWarnings("unchecked")
        List<String> fields = body.get("fields") instanceof List<?> l
                ? l.stream().map(String::valueOf).toList() : List.of();
        return metadataService.lockFields(id, fields, Boolean.TRUE.equals(body.get("automationLocked")));
    }

    @PostMapping("/{id}/reorder")
    public Map<String, Object> reorder(@PathVariable UUID id, @RequestBody Map<String, Object> body) {
        @SuppressWarnings("unchecked")
        List<UUID> order = body.get("order") instanceof List<?> l
                ? l.stream().map(v -> UUID.fromString(v.toString())).toList() : List.of();
        return metadataService.reorderEntries(id, order);
    }

    @PostMapping("/{id}/sync")
    public Map<String, Object> sync(@PathVariable UUID id) {
        return maintenance.submit(groups.findById(id).orElseThrow().getLibraryId(), "SYNC", id, List.of());
    }

    // --------------------------------------------------------------- 返工 R1：真实刮削链路

    /** 可用刮削来源（经 SPI 注册中心按组媒体类型过滤；无来源时返回空列表，不伪造入口）。 */
    @GetMapping("/{id}/scrape-sources")
    public List<Map<String, Object>> scrapeSources(@PathVariable UUID id) {
        return enrichmentService.sources(id);
    }

    /** 对组当前题名发起来源检索；受控测试来源无外部网络，结果必须由提供者真实返回。 */
    @PostMapping("/{id}/scrape-search")
    public List<ScraperSearchResult> scrapeSearch(@PathVariable UUID id,
                                                  @RequestBody Map<String, Object> body) {
        String source = body.get("source") == null ? null : body.get("source").toString();
        String query = body.get("query") == null ? null : body.get("query").toString();
        return enrichmentService.search(id, source, query);
    }

    /** 采用一条刮削结果；source 与 result.source 一致性在服务层强校验，来源证据持久化。 */
    @PostMapping("/{id}/scrape-adopt")
    public Map<String, Object> scrapeAdopt(@PathVariable UUID id,
                                           @RequestBody Map<String, Object> body) {
        String source = body.get("source") == null ? null : body.get("source").toString();
        if (body.get("result") == null) {
            throw new IllegalArgumentException("缺少 result 刮削结果");
        }
        ScraperSearchResult result = objectMapper.convertValue(body.get("result"), ScraperSearchResult.class);
        return enrichmentService.adopt(id, source, result);
    }

    @GetMapping("/{id}/manifest")
    public CollectionManifest manifest(@PathVariable UUID id) {
        return metadataService.readManifest(id);
    }

    @PostMapping(path = "/{id}/cover", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    public Map<String, Object> uploadCover(@PathVariable UUID id,
                                           @RequestParam("file") MultipartFile file,
                                           @RequestParam(value = "extension", required = false) String extension)
            throws java.io.IOException {
        String ext = extension;
        if (ext == null || ext.isBlank()) {
            String original = file.getOriginalFilename();
            int dot = original == null ? -1 : original.lastIndexOf('.');
            ext = dot >= 0 ? original.substring(dot + 1) : "bin";
        }
        return metadataService.storeCover(id, file.getBytes(), ext);
    }

    @GetMapping("/{id}/cover")
    public ResponseEntity<byte[]> cover(@PathVariable UUID id) {
        byte[] bytes = metadataService.readCover(id);
        return ResponseEntity.ok().contentType(MediaType.IMAGE_JPEG).body(bytes);
    }
}
