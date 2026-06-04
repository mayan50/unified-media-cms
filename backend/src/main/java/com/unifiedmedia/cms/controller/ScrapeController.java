package com.unifiedmedia.cms.controller;

import com.unifiedmedia.cms.entity.Asset;
import com.unifiedmedia.cms.entity.BookDetail;
import com.unifiedmedia.cms.entity.MediaDetail;
import com.unifiedmedia.cms.entity.PipelineTask;
import com.unifiedmedia.cms.enums.ScrapeStatus;
import com.unifiedmedia.cms.enums.PipelineTaskStatus;
import com.unifiedmedia.cms.pipeline.core.AssetDraft;
import com.unifiedmedia.cms.pipeline.core.MediaDetailDraft;
import com.unifiedmedia.cms.pipeline.core.ScraperSearchRequest;
import com.unifiedmedia.cms.pipeline.core.ScraperSearchResult;
import com.unifiedmedia.cms.pipeline.engine.PipelineFileTaskLifecycleManager;
import com.unifiedmedia.cms.pipeline.mapper.AssetDraftMapper;
import com.unifiedmedia.cms.pipeline.mapper.MediaDetailDraftMapper;
import com.unifiedmedia.cms.pipeline.orchestrator.PipelineOrchestrator;
import com.unifiedmedia.cms.pipeline.spi.ScraperSearchProvider;
import com.unifiedmedia.cms.plugin.SearchProviderRegistry;
import com.unifiedmedia.cms.repository.AssetRepository;
import com.unifiedmedia.cms.repository.BookDetailRepository;
import com.unifiedmedia.cms.repository.PipelineTaskRepository;
import com.unifiedmedia.cms.pipeline.sync.AssetSyncService;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.ResponseEntity;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.bind.annotation.*;

import java.util.*;

@Slf4j
@RestController
@RequestMapping("/api/scrape")
@RequiredArgsConstructor
public class ScrapeController {

    private final SearchProviderRegistry searchProviderRegistry;
    private final PipelineTaskRepository taskRepository;
    private final AssetRepository assetRepository;
    private final BookDetailRepository bookDetailRepository;
    private final AssetSyncService assetSyncService;
    private final AssetDraftMapper assetDraftMapper;
    private final MediaDetailDraftMapper detailDraftMapper;
    private final PipelineOrchestrator orchestrator;
    private final TransactionTemplate txTemplate;
    private final ObjectMapper objectMapper;
    private final PipelineFileTaskLifecycleManager lifecycleManager;

    @PostMapping("/search")
    public ResponseEntity<?> search(@RequestBody SearchRequest body) {
        Optional<ScraperSearchProvider> opt = searchProviderRegistry.getProvider(body.getSource());
        if (opt.isEmpty()) {
            return ResponseEntity.badRequest().body(Map.of("error", "Unknown source: " + body.getSource()));
        }

        ScraperSearchProvider provider = opt.get();
        if (body.getMediaType() != null &&
                !provider.getSupportedMediaTypes().contains(body.getMediaType())) {
            return ResponseEntity.badRequest().body(Map.of("error",
                    "Source " + body.getSource() + " does not support media type: " + body.getMediaType()));
        }

        ScraperSearchRequest request = ScraperSearchRequest.builder()
                .query(body.getQuery())
                .title(body.getTitle())
                .author(body.getAuthor())
                .year(body.getYear())
                .build();

        List<ScraperSearchResult> results = provider.search(request);
        return ResponseEntity.ok(results);
    }

    @GetMapping("/sources")
    public ResponseEntity<?> listSources(@RequestParam String mediaType) {
        var providers = searchProviderRegistry.getProvidersByMediaType(mediaType);
        List<Map<String, Object>> sources = new ArrayList<>();
        for (var p : providers) {
            Map<String, Object> info = new LinkedHashMap<>();
            info.put("source", p.getSource());
            info.put("label", p.getLabel());
            info.put("supportedMediaTypes", new ArrayList<>(p.getSupportedMediaTypes()));
            info.put("searchFields", p.getSearchFields());
            sources.add(info);
        }
        return ResponseEntity.ok(sources);
    }

    /**
     * 手动应用搜索结果到资产 — 通过 AssetSyncService 统一同步所有影子字段
     */
    @PostMapping("/apply")
    public ResponseEntity<?> apply(@RequestBody Map<String, Object> body) {
        try {
            // 手动反序列化，处理 MediaDetailDraft 多态
            Object resultObj = body.get("result");
            if (resultObj == null) {
                return ResponseEntity.badRequest().body(Map.of("error", "No result data"));
            }

            ScraperSearchResult result = objectMapper.convertValue(resultObj, ScraperSearchResult.class);
            if (result.getAssetDraft() == null) {
                return ResponseEntity.badRequest().body(Map.of("error", "No asset data in result"));
            }

            AssetDraft draft = result.getAssetDraft();
            draft.setDataSource(AssetDraft.DataSource.MANUAL);

            String assetIdStr = (String) body.get("assetId");
            if (assetIdStr == null) {
                return ResponseEntity.badRequest().body(Map.of("error", "No assetId"));
            }
            UUID assetId = UUID.fromString(assetIdStr);
            Asset asset = assetRepository.findById(assetId)
                    .orElseThrow(() -> new IllegalArgumentException("Asset not found: " + assetId));

            txTemplate.executeWithoutResult(status -> {
                // Merge search result draft into Asset entity
                assetDraftMapper.mergeDraftToEntity(draft, asset);

                // Sync all shadow fields (creators, tags, categories, reviews, tracks)
                assetSyncService.syncPendingData(draft, asset);

                assetRepository.save(asset);

                // Sync media detail if present
                MediaDetailDraft detailDraft = result.getDetailDraft();
                if (detailDraft != null) {
                    BookDetail bookDetail = bookDetailRepository.findByAssetId(asset.getId())
                            .orElseGet(() -> BookDetail.builder().assetId(asset.getId()).build());
                    detailDraftMapper.mergeDraftToEntity(detailDraft, bookDetail);
                    bookDetailRepository.save(bookDetail);
                }
            });

            // Update task scrape status
            Object taskIdObj = body.get("taskId");
            if (taskIdObj != null) {
                UUID taskId = UUID.fromString((String) taskIdObj);
                taskRepository.findById(taskId).ifPresent(task -> {
                    task.setScrapeStatus(ScrapeStatus.ARBITRATION_RESOLVED.name());
                    task.setManualOverride(true);
                    taskRepository.save(task);
                });
            }

            return ResponseEntity.ok(Map.of("success", true));
        } catch (Exception e) {
            log.error("[ScrapeController] Failed to apply search result", e);
            return ResponseEntity.internalServerError().body(Map.of("error", e.getMessage()));
        }
    }

    /**
     * 恢复暂停的任务 — 通过 PipelineFileTaskLifecycleManager 触发断点续跑
     */
    @PostMapping("/tasks/{taskId}/resume")
    public ResponseEntity<?> resumeTask(@PathVariable UUID taskId) {
        Optional<PipelineTask> optTask = taskRepository.findById(taskId);
        if (optTask.isEmpty()) {
            return ResponseEntity.notFound().build();
        }

        PipelineTask task = optTask.get();
        if (!PipelineTaskStatus.PENDING_ARBITRATION.name().equals(task.getStatus())) {
            return ResponseEntity.badRequest().body(Map.of("error",
                    "PipelineTask is not in PENDING_ARBITRATION state: " + task.getStatus()));
        }

        task.setStatus(PipelineTaskStatus.PENDING.name());
        task.setScrapeStatus(ScrapeStatus.ARBITRATION_RESOLVED.name());
        task.setManualOverride(true);
        taskRepository.save(task);

        // Trigger pipeline resume
        try {
            lifecycleManager.resumeTask(taskId);
        } catch (Exception e) {
            log.error("[ScrapeController] Failed to trigger resume for task {}", taskId, e);
            return ResponseEntity.internalServerError().body(Map.of("error", "Failed to trigger resume: " + e.getMessage()));
        }

        return ResponseEntity.ok(Map.of("success", true, "message", "PipelineTask queued for resume"));
    }

    /**
     * 获取任务的仲裁候选列表
     */
    @GetMapping("/tasks/{taskId}/candidates")
    public ResponseEntity<?> getCandidates(@PathVariable UUID taskId) {
        Optional<PipelineTask> optTask = taskRepository.findById(taskId);
        if (optTask.isEmpty()) {
            return ResponseEntity.notFound().build();
        }

        PipelineTask task = optTask.get();
        if (task.getArbitrationData() == null || task.getArbitrationData().isBlank()) {
            return ResponseEntity.ok(List.of());
        }

        try {
            Object candidates = objectMapper.readValue(task.getArbitrationData(), Object.class);
            return ResponseEntity.ok(candidates);
        } catch (Exception e) {
            log.warn("[ScrapeController] Failed to parse arbitration data for task {}", taskId, e);
            return ResponseEntity.ok(List.of());
        }
    }

    @lombok.Data
    public static class SearchRequest {
        private String source;
        private String mediaType;
        private String query;
        private String title;
        private String author;
        private Integer year;
    }
}