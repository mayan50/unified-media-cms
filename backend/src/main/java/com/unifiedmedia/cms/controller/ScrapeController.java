package com.unifiedmedia.cms.controller;

import com.unifiedmedia.cms.entity.Asset;
import com.unifiedmedia.cms.entity.BookDetail;
import com.unifiedmedia.cms.entity.MediaDetail;
import com.unifiedmedia.cms.entity.PipelineTask;
import com.unifiedmedia.cms.pipeline.core.ScrapeStatus;
import com.unifiedmedia.cms.pipeline.core.PipelineTaskStatus;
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
            return ResponseEntity.badRequest().body(Map.of("error", "Bad Request", "message", "Unknown source: " + body.getSource()));
        }

        ScraperSearchProvider provider = opt.get();
        if (body.getMediaType() != null &&
                !provider.getSupportedMediaTypes().stream()
                        .anyMatch(t -> t != null && t.equalsIgnoreCase(body.getMediaType()))) {
            return ResponseEntity.badRequest().body(Map.of("error", "Bad Request",
                    "message", "Source " + body.getSource() + " does not support media type: " + body.getMediaType()));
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
        Object resultObj = body.get("result");
        if (resultObj == null) {
            return ResponseEntity.badRequest().body(Map.of("error", "Bad Request", "message", "Missing result field"));
        }

        ScraperSearchResult result = objectMapper.convertValue(resultObj, ScraperSearchResult.class);
        if (result.getAssetDraft() == null) {
            return ResponseEntity.badRequest().body(Map.of("error", "Bad Request", "message", "No asset data in result"));
        }

        AssetDraft draft = result.getAssetDraft();
        draft.setDataSource(AssetDraft.DataSource.MANUAL);

        String assetIdStr = (String) body.get("assetId");
        if (assetIdStr == null) {
            return ResponseEntity.badRequest().body(Map.of("error", "Bad Request", "message", "Missing assetId field"));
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

            // Update task scrape status — 在同一事务中，确保数据一致性
            Object taskIdObj = body.get("taskId");
            if (taskIdObj != null) {
                UUID taskId = UUID.fromString((String) taskIdObj);
                taskRepository.findById(taskId).ifPresent(task -> {
                    task.setScrapeStatus(ScrapeStatus.ARBITRATION_RESOLVED.name());
                    task.setManualOverride(true);
                    taskRepository.save(task);
                });
            }
        });

        return ResponseEntity.ok(Map.of("success", true));
    }

    /**
     * 恢复暂停的任务 — 通过 PipelineFileTaskLifecycleManager 触发断点续跑
     * @param mode 恢复模式: "skip" 跳过不补元数据; "ai" 让 AI 补全元数据
     */
    @PostMapping("/tasks/{taskId}/resume")
    public ResponseEntity<?> resumeTask(@PathVariable UUID taskId,
                                        @RequestParam(defaultValue = "skip") String mode) {
        PipelineTask task = taskRepository.findById(taskId)
                .orElseThrow(() -> new IllegalArgumentException("PipelineTask not found: " + taskId));

        if (!PipelineTaskStatus.PENDING_ARBITRATION.name().equals(task.getStatus())) {
            throw new IllegalStateException("PipelineTask is not in PENDING_ARBITRATION state: " + task.getStatus());
        }

        task.setStatus(PipelineTaskStatus.PENDING.name());
        task.setScrapeStatus(ScrapeStatus.ARBITRATION_RESOLVED.name());
        task.setManualOverride(true);
        task.setAiRequested("ai".equalsIgnoreCase(mode));
        taskRepository.save(task);

        lifecycleManager.resumeTask(taskId);

        return ResponseEntity.ok(Map.of("success", true, "message", "PipelineTask queued for resume", "mode", mode));
    }

    /**
     * 获取任务的仲裁候选列表
     */
    @GetMapping("/tasks/{taskId}/candidates")
    public ResponseEntity<?> getCandidates(@PathVariable UUID taskId) {
        PipelineTask task = taskRepository.findById(taskId)
                .orElseThrow(() -> new IllegalArgumentException("PipelineTask not found: " + taskId));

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