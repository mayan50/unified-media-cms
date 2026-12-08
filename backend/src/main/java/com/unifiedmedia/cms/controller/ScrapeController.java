package com.unifiedmedia.cms.controller;

import com.unifiedmedia.cms.entity.PipelineRunStatus;
import com.unifiedmedia.cms.entity.PipelineTask;
import com.unifiedmedia.cms.pipeline.core.ScrapeStatus;
import com.unifiedmedia.cms.pipeline.core.PipelineTaskStatus;
import com.unifiedmedia.cms.pipeline.core.ScraperSearchRequest;
import com.unifiedmedia.cms.pipeline.core.ScraperSearchResult;
import com.unifiedmedia.cms.product.BookTaskResumption;
import com.unifiedmedia.cms.pipeline.spi.ScraperSearchProvider;
import com.unifiedmedia.cms.plugin.SearchProviderRegistry;
import com.unifiedmedia.cms.repository.PipelineTaskRepository;
import com.unifiedmedia.cms.repository.PipelineRunRepository;
import com.unifiedmedia.cms.service.SourceArbitrationService;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.unifiedmedia.cms.pipeline.run.PipelineRunService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.util.*;

@Slf4j
@RestController
@RequestMapping("/api/scrape")
@RequiredArgsConstructor
public class ScrapeController {

    private final SearchProviderRegistry searchProviderRegistry;
    private final PipelineRunService runService;
    private final com.unifiedmedia.cms.pipeline.run.PipelineRunExecutor runExecutor;
    private final PipelineTaskRepository taskRepository;
    private final PipelineRunRepository runRepository;
    private final SourceArbitrationService sourceArbitrationService;
    private final com.unifiedmedia.cms.repository.PipelineSourceArbitrationRepository sourceArbitrationRepository;
    private final com.unifiedmedia.cms.service.SourceArbitrationCommandService sourceArbitrationCommandService;
    private final ObjectMapper objectMapper;
    private final BookTaskResumption lifecycleManager;
    private final com.unifiedmedia.cms.content.SourceSelectionImageService sourceImages;
    private final com.unifiedmedia.cms.plugin.SourceSearchService sourceSearch;
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.unifiedmedia.cms.product.ProductService productService;
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.unifiedmedia.cms.product.BuiltInProductCatalog productCatalog;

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

        boolean bookQuery="Book".equalsIgnoreCase(body.getMediaType())
                || body.getMediaType()==null && provider.getSupportedMediaTypes().size()==1
                    && provider.getSupportedMediaTypes().stream().anyMatch("Book"::equalsIgnoreCase);
        // Match automatic book sources' query normalization, without changing stored metadata or author evidence.
        boolean hasExplicitId = body.getExternalId() != null && !body.getExternalId().isBlank();
        ScraperSearchRequest request = ScraperSearchRequest.builder()
                .query(hasExplicitId ? body.getExternalId().strip() : (bookQuery&&body.getQuery()!=null?com.unifiedmedia.cms.pipeline.core.TitleMatchUtil.cleanSearchQuery(body.getQuery()):body.getQuery()))
                .title(hasExplicitId ? null : (bookQuery&&body.getTitle()!=null?com.unifiedmedia.cms.pipeline.core.TitleMatchUtil.cleanSearchQuery(body.getTitle()):body.getTitle()))
                .author(body.getAuthor())
                .year(body.getYear())
                .externalId(hasExplicitId ? body.getExternalId().strip() : null)
                .build();

        List<ScraperSearchResult> results = sourceSearch.search(provider, request);
        return ResponseEntity.ok(results);
    }

    /**
     * 混合搜索：默认勾选当前全局元数据来源中已启用的项，允许临时加选、取消或只留一个；
     * 临时选择仅用于本次请求，绝不修改全局配置。
     */
    @PostMapping("/hybrid-search")
    public ResponseEntity<?> hybridSearch(@RequestBody HybridSearchRequest body) {
        String mediaType = (body.getMediaType() == null || body.getMediaType().isBlank()) ? "Book" : body.getMediaType();
        var availableProviders = searchProviderRegistry.getProvidersByMediaType(mediaType);
        Map<String, ScraperSearchProvider> byId = new LinkedHashMap<>();
        for (var p : availableProviders) byId.put(p.getSource(), p);

        List<String> defaultSources = resolveDefaultEnabledSources(availableProviders);
        List<String> targetSources;
        if (body.getSources() != null) {
            targetSources = new ArrayList<>();
            for (String s : body.getSources()) {
                if (s == null || s.isBlank()) continue;
                if (!byId.containsKey(s)) {
                    return ResponseEntity.badRequest().body(Map.of("error", "Bad Request",
                            "message", "Unknown or unsupported source: " + s));
                }
                if (!targetSources.contains(s)) targetSources.add(s);
            }
        } else {
            targetSources = defaultSources;
        }
        // 全局全关或本次临时清空来源时：保持零来源、零查询，绝不回退查询全部来源。
        if (targetSources.isEmpty()) {
            Map<String, Object> emptyResponse = new LinkedHashMap<>();
            emptyResponse.put("defaultSources", defaultSources);
            emptyResponse.put("queriedSources", List.of());
            emptyResponse.put("sourceOutcomes", List.of());
            emptyResponse.put("results", List.of());
            return ResponseEntity.ok(emptyResponse);
        }

        boolean hasExplicitId = body.getExternalId() != null && !body.getExternalId().isBlank();
        boolean bookQuery = "Book".equalsIgnoreCase(mediaType);
        String rawTitle = body.getTitle() != null && !body.getTitle().isBlank() ? body.getTitle() : body.getQuery();
        List<String> variants = !hasExplicitId && bookQuery && rawTitle != null && !rawTitle.isBlank()
                ? com.unifiedmedia.cms.pipeline.core.TitleMatchUtil.queryVariants(rawTitle, null)
                : (!hasExplicitId && rawTitle != null && !rawTitle.isBlank() ? List.of(rawTitle) : List.of());

        List<Map<String, Object>> sourceOutcomes = new ArrayList<>();
        List<ScraperSearchResult> allResults = new ArrayList<>();
        for (String sourceId : targetSources) {
            ScraperSearchProvider provider = byId.get(sourceId);
            Map<String, Object> outcome = new LinkedHashMap<>();
            outcome.put("source", sourceId);
            outcome.put("label", provider.getLabel());
            try {
                List<ScraperSearchResult> found = List.of();
                if (hasExplicitId) {
                    ScraperSearchRequest req = ScraperSearchRequest.builder()
                            .externalId(body.getExternalId().strip())
                            .query(body.getExternalId().strip())
                            .author(body.getAuthor()).year(body.getYear()).build();
                    found = sourceSearch.search(provider, req);
                } else if (variants.isEmpty()) {
                    ScraperSearchRequest req = ScraperSearchRequest.builder()
                            .query(body.getQuery()).title(body.getTitle())
                            .author(body.getAuthor()).year(body.getYear()).build();
                    found = sourceSearch.search(provider, req);
                } else {
                    for (String variant : variants) {
                        ScraperSearchRequest req = ScraperSearchRequest.builder()
                                .query(variant).title(variant)
                                .author(body.getAuthor()).year(body.getYear()).build();
                        found = sourceSearch.search(provider, req);
                        if (!found.isEmpty()) break;
                    }
                }
                outcome.put("status", found.isEmpty() ? "EMPTY" : "FOUND");
                outcome.put("count", found.size());
                allResults.addAll(found);
            } catch (Exception e) {
                log.warn("[ScrapeController] hybrid-search source {} failed: {}", sourceId, e.getMessage());
                outcome.put("status", "ERROR");
                outcome.put("count", 0);
                outcome.put("error", com.unifiedmedia.cms.security.SafeErrorSummaries.summarize(e.getMessage()));
            }
            sourceOutcomes.add(outcome);
        }

        Map<String, Object> response = new LinkedHashMap<>();
        response.put("defaultSources", defaultSources);
        response.put("queriedSources", targetSources);
        response.put("sourceOutcomes", sourceOutcomes);
        response.put("results", allResults);
        return ResponseEntity.ok(response);
    }

    /** 裁决页初始化上下文：优先展示自动整理阶段已核对过的候选、来源与冲突点。 */
    @GetMapping("/tasks/{taskId}/arbitration-context")
    public ResponseEntity<?> arbitrationContext(@PathVariable UUID taskId) {
        var task = taskRepository.findById(taskId).orElse(null);
        if (task == null) return ResponseEntity.notFound().build();
        var pendingRows = sourceArbitrationRepository.findByTaskIdAndStatus(taskId, "PENDING");
        var primary = pendingRows.size() == 1 ? pendingRows.get(0) : null;
        List<Object> checkedSources = List.of();
        List<ScraperSearchResult> checkedCandidates = new ArrayList<>();
        String arbitrationReason = null;
        if (task.getOrganizationOutcome() != null
                && task.getOrganizationOutcome().get("metadata") instanceof Map<?, ?> meta) {
            if (meta.get("arbitrationReason") instanceof String r && !r.isBlank()) {
                arbitrationReason = r;
            }
            if (meta.get("sources") instanceof List<?> list) {
                checkedSources = new ArrayList<>(list);
            }
            if (meta.get("conflictCandidates") instanceof List<?> conflicts && !conflicts.isEmpty()) {
                checkedCandidates.addAll(extractAdoptableFromCandidateList(conflicts, checkedSources, arbitrationReason));
            } else if (!checkedSources.isEmpty()) {
                checkedCandidates.addAll(extractAdoptableCandidates(checkedSources));
            }
        }
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("taskId", taskId.toString());
        result.put("pendingSource", primary != null ? primary.getSourceId() : null);
        result.put("pendingDecisionId", primary != null ? primary.getId().toString() : null);
        result.put("safeSummary", primary != null ? primary.getSafeSummary() : null);
        result.put("arbitrationReason", arbitrationReason);
        result.put("checkedSources", checkedSources);
        result.put("candidates", checkedCandidates);
        result.put("defaultSources", resolveDefaultEnabledSources(searchProviderRegistry.getProvidersByMediaType("Book")));
        return ResponseEntity.ok(result);
    }

    /** 将自动整理阶段已核对且具备完整来源条目 ID 的候选还原为可直接采用的 ScraperSearchResult（含完整 AssetDraft + BookDetailDraft）。 */
    private List<ScraperSearchResult> extractAdoptableFromCandidateList(List<?> candList, List<?> checkedSources, String arbitrationReason) {
        Map<String, Map<?, ?>> sourceMetaById = new LinkedHashMap<>();
        for (Object item : checkedSources) {
            if (item instanceof Map<?, ?> src && src.get("source") instanceof String s && !s.isBlank()) {
                sourceMetaById.put(s, src);
            }
        }
        List<ScraperSearchResult> out = new ArrayList<>();
        for (Object candObj : candList) {
            if (!(candObj instanceof Map<?, ?> cand)) continue;
            String sourceId = cand.get("source") instanceof String s ? s : null;
            if (sourceId == null || sourceId.isBlank()) continue;
            Map<?, ?> srcMeta = sourceMetaById.get(sourceId);
            String status = srcMeta != null && srcMeta.get("status") instanceof String s ? s : "";
            if ("NOT_FOUND".equals(status) || "ERROR".equals(status) || "SKIPPED".equals(status) || "DISABLED".equals(status)) {
                continue;
            }
            if (Boolean.TRUE.equals(cand.get("excluded"))) continue;
            String conflictReason = srcMeta != null && srcMeta.get("matchReasonText") instanceof String s && !s.isBlank()
                    ? s : (arbitrationReason != null ? arbitrationReason : "");
            ScraperSearchResult built = buildAdoptableResult(sourceId, status, conflictReason, cand);
            if (built != null) out.add(built);
        }
        return out;
    }

    /** 兼容路径：从 sources[*].candidates 中只提取具备完整来源条目 ID 的候选；仅题名摘要保留在 checkedSources 作为查询历史，不转成可点击采用项。 */
    private List<ScraperSearchResult> extractAdoptableCandidates(List<?> sourcesList) {
        List<ScraperSearchResult> out = new ArrayList<>();
        for (Object item : sourcesList) {
            if (!(item instanceof Map<?, ?> src)) continue;
            String sourceId = src.get("source") instanceof String s ? s : null;
            if (sourceId == null || sourceId.isBlank()) continue;
            String status = src.get("status") instanceof String s ? s : "";
            if (!"NEEDS_SELECTION".equals(status)) continue;
            String conflictReason = src.get("matchReasonText") instanceof String s ? s : "";
            if (src.get("candidates") instanceof List<?> candList && !candList.isEmpty()) {
                for (Object candObj : candList) {
                    if (!(candObj instanceof Map<?, ?> cand)) continue;
                    String candSource = cand.get("source") instanceof String cs && !cs.isBlank() ? cs : sourceId;
                    ScraperSearchResult built = buildAdoptableResult(candSource, status, conflictReason, cand);
                    if (built != null) out.add(built);
                }
            }
        }
        return out;
    }

    private ScraperSearchResult buildAdoptableResult(String sourceId, String status, String conflictReason, Map<?, ?> cand) {
        String title = cand.get("title") instanceof String t ? t.strip() : null;
        String externalId = cand.get("externalId") instanceof String eid ? eid.strip() : null;
        if (title == null || title.isBlank() || externalId == null || externalId.isBlank()) {
            return null;
        }
        var draft = new com.unifiedmedia.cms.pipeline.core.AssetDraft();
        draft.setTitle(title);
        draft.setMediaType("BOOK");
        draft.addExternalId(sourceId, externalId, null);
        if (cand.get("summary") instanceof String sum && !sum.isBlank()) draft.setSummary(sum);
        if (cand.get("authors") instanceof List<?> authors) {
            for (Object a : authors) {
                if (a instanceof String name && !name.isBlank()) {
                    draft.addCreator(com.unifiedmedia.cms.pipeline.core.CreatorRole.AUTHOR, name.strip());
                }
            }
        }
        if (cand.get("categories") instanceof List<?> cats) {
            for (Object c : cats) {
                if (c instanceof String name && !name.isBlank()) draft.getPendingCategoryNames().add(name.strip());
            }
        }
        if (cand.get("tags") instanceof List<?> tags) {
            for (Object tg : tags) {
                if (tg instanceof String name && !name.isBlank()) draft.getPendingTagNames().add(name.strip());
            }
        }

        var detail = new com.unifiedmedia.cms.pipeline.core.BookDetailDraft();
        boolean hasDetail = false;
        var detailExtra = new LinkedHashMap<String, Object>();
        if (cand.get("publisher") instanceof String pub && !pub.isBlank()) {
            detail.setPublisher(pub.strip());
            hasDetail = true;
        }
        if (cand.get("publishedDate") instanceof String pd && !pd.isBlank()) {
            detail.setPublishedDate(pd.strip());
            detailExtra.put("publishedDateText", pd.strip());
            hasDetail = true;
        }
        if (cand.get("language") instanceof String lang && !lang.isBlank()) {
            detail.setLanguage(lang.strip());
            hasDetail = true;
        }
        if (cand.get("pages") instanceof Number p && p.intValue() > 0) {
            detail.setPages(p.intValue());
            hasDetail = true;
        }
        if (cand.get("completionStatus") instanceof String cs && !cs.isBlank()) {
            detail.setCompletionStatus(cs.strip());
            hasDetail = true;
        }
        if (cand.get("isbn") instanceof String isbn && !isbn.isBlank()) {
            String cleanIsbn = isbn.strip();
            detailExtra.put("isbn", cleanIsbn);
            draft.addExternalId("isbn", cleanIsbn, null);
            hasDetail = true;
        }
        if (!detailExtra.isEmpty()) {
            detail.setExtraData(detailExtra);
        }

        var extra = new LinkedHashMap<String, String>();
        if (!status.isBlank()) extra.put("checkedStatus", status);
        if (!conflictReason.isBlank()) extra.put("conflictReason", conflictReason);
        if (cand.get("edition") instanceof String ed && !ed.isBlank()) extra.put("edition", ed.strip());
        if (cand.get("isbn") instanceof String isbn && !isbn.isBlank()) extra.put("isbn", isbn.strip());
        if (cand.get("publisher") instanceof String pub && !pub.isBlank()) extra.put("publisher", pub.strip());
        if (cand.get("publishedDate") instanceof String pd && !pd.isBlank()) extra.put("publishedDate", pd.strip());
        return new ScraperSearchResult(sourceId, externalId, null, draft, hasDetail ? detail : null, extra);
    }

    private List<String> resolveDefaultEnabledSources(List<ScraperSearchProvider> availableProviders) {
        if (productService == null) {
            return availableProviders.stream().map(ScraperSearchProvider::getSource).toList();
        }
        try {
            var settings = productService.organizerSettings();
            @SuppressWarnings("unchecked")
            Map<String, Object> caps = settings.get("capabilities") instanceof Map<?, ?> m
                    ? (Map<String, Object>) m : Map.of();
            Set<String> availableIds = new LinkedHashSet<>();
            for (var p : availableProviders) availableIds.add(p.getSource());
            List<String> enabled = new ArrayList<>();
            if (productCatalog != null) {
                for (var src : productCatalog.sources()) {
                    if (availableIds.contains(src.id()) && Boolean.TRUE.equals(caps.get(src.capabilityId()))) {
                        enabled.add(src.id());
                    }
                }
            } else {
                for (var p : availableProviders) {
                    if (Boolean.TRUE.equals(caps.get("metadata." + p.getSource()))) {
                        enabled.add(p.getSource());
                    }
                }
            }
            return enabled;
        } catch (Exception e) {
            return availableProviders.stream().map(ScraperSearchProvider::getSource).toList();
        }
    }

    @GetMapping("/sources")
    public ResponseEntity<?> listSources(@RequestParam String mediaType) {
        var providers = searchProviderRegistry.getProvidersByMediaType(mediaType);
        Set<String> defaultEnabled = new HashSet<>(resolveDefaultEnabledSources(providers));
        List<Map<String, Object>> sources = new ArrayList<>();
        for (var p : providers) {
            Map<String, Object> info = new LinkedHashMap<>();
            info.put("source", p.getSource());
            info.put("label", p.getLabel());
            info.put("supportedMediaTypes", new ArrayList<>(p.getSupportedMediaTypes()));
            info.put("searchFields", p.getSearchFields());
            info.put("enabledByDefault", defaultEnabled.contains(p.getSource()));
            sources.add(info);
        }
        return ResponseEntity.ok(sources);
    }

    /**
     * 手动应用搜索结果到资产 —— 资产写入与来源裁决由命令服务在同一事务内完成。
     */
    @PostMapping("/apply")
    public ResponseEntity<?> apply(@RequestBody Map<String, Object> body) {
        // ── PLUGIN-03B.2 三：Controller 只做 HTTP 参数校验；状态机在命令服务单一事务内 ──
        Object resultObj = body.get("result");
        if (resultObj == null) {
            return ResponseEntity.badRequest().body(Map.of("error", "Bad Request", "message", "Missing result field"));
        }
        ScraperSearchResult result = objectMapper.convertValue(resultObj, ScraperSearchResult.class);
        if (result.getAssetDraft() == null) {
            return ResponseEntity.badRequest().body(Map.of("error", "Bad Request", "message", "No asset data in result"));
        }
        // 六.6：request.source / result.source 必须一致（空/不同/伪造 → 400；不回退 body.source）
        String requestSource = body.get("source") != null ? String.valueOf(body.get("source")) : null;
        if (requestSource == null || requestSource.isBlank()
                || result.getSource() == null || !requestSource.equals(result.getSource())) {
            return ResponseEntity.badRequest().body(Map.of("error", "Bad Request",
                    "message", "source 与 result.source 必须一致且非空"));
        }
        String assetIdStr = (String) body.get("assetId");
        if (assetIdStr == null) {
            return ResponseEntity.badRequest().body(Map.of("error", "Bad Request", "message", "Missing assetId field"));
        }
        Object taskIdBodyObj = body.get("taskId");
        if (taskIdBodyObj == null) {
            return ResponseEntity.badRequest().body(Map.of("error", "Bad Request", "message", "Missing taskId field"));
        }
        UUID appliedTaskId;
        UUID assetId;
        UUID expectedDecisionId;
        try {
            appliedTaskId = UUID.fromString(String.valueOf(taskIdBodyObj));
            assetId = UUID.fromString(assetIdStr);
            expectedDecisionId=body.get("expectedDecisionId")==null?null:UUID.fromString(String.valueOf(body.get("expectedDecisionId")));
        } catch (IllegalArgumentException e) {
            return ResponseEntity.badRequest().body(Map.of("error", "Bad Request", "message", "taskId/assetId 非法"));
        }

        var command = new com.unifiedmedia.cms.service.SourceArbitrationCommandService.ApplyCommand(
                appliedTaskId, assetId, requestSource, result.getAssetDraft(), result.getDetailDraft(),expectedDecisionId);
        if(result.getExternalId()!=null && !result.getExternalId().isBlank()
                && result.getAssetDraft().getPendingExternalIds().stream().noneMatch(id->
                    result.getSource().equals(id.get("source")) && result.getExternalId().equals(id.get("identifier"))))
            result.getAssetDraft().addExternalId(result.getSource(),result.getExternalId(),result.getExternalUrl());
        com.unifiedmedia.cms.service.SourceArbitrationCommandService.ApplyResult applied;
        try {
            applied = sourceImages.apply(command);
        } catch (com.unifiedmedia.cms.service.SourceArbitrationCommandService.SourceArbitrationNotFoundException e) {
            return ResponseEntity.status(404).body(Map.of("error", "Not Found",
                    "message", e.getMessage(), "taskId", appliedTaskId.toString()));
        } catch (IllegalStateException e) {
            // 含 SourceArbitrationConflictException；六.10：409 —— 前端将重新拉取权威状态；
            // 来源行/Asset/Task/Run 均未变化
            return ResponseEntity.status(409).body(Map.of("error", "Conflict",
                    "message", e.getMessage(), "taskId", appliedTaskId.toString()));
        } catch (IllegalArgumentException e) {
            return ResponseEntity.badRequest().body(Map.of("error", "Bad Request",
                    "message", e.getMessage()));
        }

        // 八（3B.1）：事务提交成功后一次性派发异步 resume
        ResumeDispatchResult dispatch = applied.runId() != null
                ? dispatchResumeAfterCommit(appliedTaskId, applied.runId(), "skip")
                : ResumeDispatchResult.rejected("PENDING_ARBITRATION", "PENDING_ARBITRATION");
        if (!dispatch.accepted()) {
            return ResponseEntity.status(503).body(Map.of(
                    "error", "Service Unavailable",
                    "message", "来源裁决已保存，但恢复任务派发失败",
                    "resumed", false,
                    "dispatchAccepted", false,
                    "taskStatus", dispatch.taskStatus(),
                    "runStatus", dispatch.runStatus(),
                    "resolvedSource", applied.resolvedSource(),
                    "taskId", applied.taskId().toString(),
                    "runId", applied.runId() != null ? applied.runId().toString() : ""));
        }
        return resumeAcceptedResponse(dispatch, Map.of(
                "resolvedSource", applied.resolvedSource(),
                "taskId", applied.taskId().toString(),
                "runId", applied.runId() != null ? applied.runId().toString() : ""));
    }

    /**
     * 恢复派发结果。三种"接受"必须与失败区分开，前端据此决定是否还需要
     * 显示手动"继续任务"：
     * <ul>
     *   <li>{@code DISPATCHED}：本次已激活并派发执行（原有路径）；</li>
     *   <li>{@code QUEUED_BEHIND_RUN}：同作业其他任务正在执行，Run 仍持有执行权。
     *       裁决与"待续跑"标记已在同一事务提交，执行结束时由持权 worker 接手，
     *       不需要用户重复点击；</li>
     *   <li>{@code ALREADY_RESUMED}：并发请求/收割已经把它接上，不重复执行。</li>
     * </ul>
     */
    private record ResumeDispatchResult(boolean accepted, boolean resumed, String taskStatus,
                                        String runStatus, String handover) {
        private static ResumeDispatchResult rejected(String taskStatus, String runStatus) {
            return new ResumeDispatchResult(false, false, taskStatus, runStatus, null);
        }
        private static ResumeDispatchResult dispatched() {
            return new ResumeDispatchResult(true, true, PipelineTaskStatus.PENDING.name(),
                    PipelineRunStatus.RUNNING.name(), "DISPATCHED");
        }
        private static ResumeDispatchResult queued(String taskStatus, String runStatus) {
            return new ResumeDispatchResult(true, false, taskStatus, runStatus, "QUEUED_BEHIND_RUN");
        }
        private static ResumeDispatchResult alreadyResumed(String taskStatus) {
            return new ResumeDispatchResult(true, true, taskStatus, null, "ALREADY_RESUMED");
        }
    }

    /** 接受语义统一出口：真正续跑/已续跑 200，交给在途执行接手 202（前端按 2xx 处理）。 */
    private ResponseEntity<?> resumeAcceptedResponse(ResumeDispatchResult dispatch,
                                                     Map<String, Object> extra) {
        Map<String, Object> payload = new java.util.LinkedHashMap<>(extra);
        payload.put("success", true);
        payload.put("dispatchAccepted", true);
        payload.put("resumed", dispatch.resumed());
        payload.put("queued", !dispatch.resumed());
        payload.put("handover", dispatch.handover());
        payload.putIfAbsent("taskStatus", dispatch.taskStatus());
        if (dispatch.runStatus() != null) payload.putIfAbsent("runStatus", dispatch.runStatus());
        return ResponseEntity.status(dispatch.resumed() ? 200 : 202).body(payload);
    }

    /**
     * 事务提交后的异步 resume 派发（一次；派发拒绝保持既有安全语义，不回滚来源行）。
     * <p>
     * 决策事务已同时写入"已裁决待续跑"标记，所以这里只是"尝试立刻接上"：
     * Run 正被同作业其他任务占用时不报错、不重试，交给该执行的 worker 在释放
     * 执行权后接手（见 {@code RunResumeHandover}）。
     */
    private ResumeDispatchResult dispatchResumeAfterCommit(UUID taskId, UUID runId, String mode) {
        try {
            var run = runRepository.findById(runId).orElse(null);
            if (run == null) {
                return ResumeDispatchResult.rejected(currentTaskStatus(taskId), "NOT_FOUND");
            }
            // activateRunForResume 在独立事务中原子激活（409 冲突校验）
            var activated = runService.activateRunForResume(taskId, t -> {
                t.setStatus(PipelineTaskStatus.PENDING.name());
                t.setScrapeStatus(ScrapeStatus.ARBITRATION_RESOLVED.name());
                t.setAiRequested("ai".equalsIgnoreCase(mode));
                // 接管即消费：同一张续跑凭据不会被第二个 worker 再领一次。
                com.unifiedmedia.cms.service.ResumeCredential.consume(t);
            });
            boolean submitted = runExecutor.dispatch("resume", activated.getId(), taskId,
                    () -> lifecycleManager.resumeTask(taskId, activated.getId()));
            if (!submitted) {
                log.warn("[ScrapeController] resume dispatch rejected post-commit (task={})", taskId);
                return ResumeDispatchResult.rejected(currentTaskStatus(taskId), currentRunStatus(runId));
            }
            return ResumeDispatchResult.dispatched();
        } catch (com.unifiedmedia.cms.pipeline.run.PipelineRunService.ActiveRunExistsException busy) {
            // 同作业其他任务正在执行：裁决已保存，恢复请求留在任务行上，执行结束即接手。
            log.info("[ScrapeController] resume queued behind the running execution for task {}: {}",
                    taskId, busy.getMessage());
            return ResumeDispatchResult.queued(currentTaskStatus(taskId), currentRunStatus(runId));
        } catch (Exception e) {
            // 提交后派发失败不回滚裁决；保留来源 RESOLVED，前端可经权威状态刷新看到
            var current = taskRepository.findById(taskId).orElse(null);
            if (current != null && !com.unifiedmedia.cms.service.RunResumeHandover.awaitsResume(current)) {
                // 已被并发的收割/其他请求接上（任务离开待裁决态），不是失败，也不重复执行
                log.info("[ScrapeController] resume already taken over for task {} (status={})",
                        taskId, current.getStatus());
                return ResumeDispatchResult.alreadyResumed(current.getStatus());
            }
            log.error("[ScrapeController] post-commit resume dispatch failed for task {}: {}", taskId, e.getMessage());
            return ResumeDispatchResult.rejected(currentTaskStatus(taskId), currentRunStatus(runId));
        }
    }

    private String currentTaskStatus(UUID taskId) {
        return taskRepository.findById(taskId)
                .map(PipelineTask::getStatus)
                .filter(Objects::nonNull)
                .orElse("UNKNOWN");
    }

    private String currentRunStatus(UUID runId) {
        return runRepository.findById(runId)
                .map(r -> r.getStatus() != null ? r.getStatus().name() : "UNKNOWN")
                .orElse("NOT_FOUND");
    }

    /**
     * 同步恢复端点 — 与异步端点（/resume）共用统一入口
     * {@link BookTaskResumption}：Run 原子激活（含 409 冲突校验）由
     * activateRunForResume 完成，同步执行并等待结果。
     * <p>
     * 响应语义：仅当目标 Task 真正恢复成功（SUCCESS/WARN）时返回 200；
     * Task 仍为 PENDING_ARBITRATION 时返回 409（保留状态，需再次处理/裁决）；
     * 其他失败（Task/Run 已由 worker 落库为 FAILED）返回 500 + 简洁安全消息。
     */
    @PostMapping("/tasks/{taskId}/resume-sync")
    public ResponseEntity<?> resumeTaskSync(@PathVariable UUID taskId,
                                             @RequestParam(defaultValue = "skip") String mode) {
        try {
            com.unifiedmedia.cms.entity.PipelineRun run = activateForResume(taskId, mode);
            var outcome = lifecycleManager.resumeTaskSync(taskId, run.getId());
            if (outcome.success()) {
                return ResponseEntity.ok(Map.of(
                        "success", true, "message", "PipelineTask resumed synchronously",
                        "mode", mode, "taskId", taskId.toString(),
                        "runId", run.getId().toString(), "taskStatus", outcome.taskStatus()));
            }
            if ("PENDING_ARBITRATION".equals(outcome.taskStatus())) {
                // 仍需再次处理/裁决 —— 保留状态，不误改为 FAILED
                return ResponseEntity.status(409).body(Map.of(
                        "error", "Conflict",
                        "message", outcome.message() != null ? outcome.message() : "任务仍待裁决",
                        "taskId", taskId.toString(),
                        "runId", run.getId().toString(),
                        "taskStatus", outcome.taskStatus()));
            }
            if ("CANCELLED".equals(outcome.taskStatus())) {
                // ★ DEV-06C.3：同步取消 → 409 + 取消语义（绝不返回 500 / 堆栈）
                return ResponseEntity.status(409).body(Map.of(
                        "error", "Cancelled",
                        "message", outcome.message() != null ? outcome.message() : "任务已取消",
                        "taskId", taskId.toString(),
                        "runId", run.getId().toString(),
                        "taskStatus", "CANCELLED"));
            }
            return ResponseEntity.internalServerError().body(Map.of(
                    "error", "Resume failed",
                    "message", outcome.message() != null ? outcome.message() : "恢复失败",
                    "taskId", taskId.toString(),
                    "runId", run.getId().toString(),
                    "taskStatus", outcome.taskStatus() != null ? outcome.taskStatus() : "FAILED"));
        } catch (PipelineRunService.ActiveRunExistsException e) {
            return ResponseEntity.status(409).body(Map.of("error", "Conflict", "message", e.getMessage()));
        } catch (IllegalStateException | IllegalArgumentException e) {
            return ResponseEntity.badRequest().body(Map.of("error", "Bad Request", "message", e.getMessage()));
        } catch (Exception e) {
            log.error("[ScrapeController] resumeTaskSync failed for task {}", taskId, e);
            return ResponseEntity.internalServerError().body(Map.of(
                    "error", "Resume failed",
                    "message", "resume 执行异常，请查看后端日志",
                    "taskId", taskId.toString()));
        }
    }

    /**
     * ★ DEV-03.2/03.3 统一激活入口：只允许 PENDING_ARBITRATION 状态（严格的 Run 生命周期下
     * 不再存在"卡在 PENDING"的遗留场景，PENDING 兜底已删除）；Task 状态预处理 + Run
     * 原子激活在同一事务内完成；同步/异步 resume 共用，不再重复实现。
     *
     * @return 已激活的 Run（事务已提交，可安全传递给异步 worker）
     */
    private com.unifiedmedia.cms.entity.PipelineRun activateForResume(UUID taskId, String mode) {
        com.unifiedmedia.cms.entity.PipelineTask task = taskRepository.findById(taskId)
                .orElseThrow(() -> new IllegalArgumentException("PipelineTask not found: " + taskId));
        // PLUGIN-03B.1 四：取消中的 Run 拒绝 resume（fail closed；正确实现：按 runId 查 Run）
        if (task.getRunId() != null) {
            sourceArbitrationService.assertRunNotCancelling(task.getRunId());
        }
        return runService.activateRunForResume(taskId, t -> {
            String waitingKind = com.unifiedmedia.cms.service.ResumeCredential.waitingKind(t);
            t.setStatus(PipelineTaskStatus.PENDING.name());
            if ("DOCUMENT_PURPOSE".equals(waitingKind) || com.unifiedmedia.cms.product.BookTargetConflictReview.WAITING_KIND.equals(waitingKind)) {
                if (t.getOrganizationOutcome() != null && t.getOrganizationOutcome().containsKey("waiting")) {
                    var outcome = new java.util.LinkedHashMap<>(t.getOrganizationOutcome());
                    outcome.remove("waiting");
                    t.setOrganizationOutcome(outcome);
                }
            } else {
                t.setScrapeStatus(ScrapeStatus.ARBITRATION_RESOLVED.name());
                t.setAiRequested("ai".equalsIgnoreCase(mode));
            }
            // 手动"继续任务"同样消费凭据：恢复只执行一次，同一凭据不会被执行两次。
            com.unifiedmedia.cms.service.ResumeCredential.consume(t);
        });
    }

    /**
     * 恢复暂停的任务 — 通过固定图书流程使用已保存结果继续处理
     * @param mode 恢复模式: "skip" 跳过不补元数据; "ai" 让 AI 补全元数据
     */
    /**
     * 恢复暂停的任务 — Run 原子激活（409 冲突返回）提交后再异步执行（提交后语义）。
     */
    @PostMapping("/tasks/{taskId}/resume")
    public ResponseEntity<?> resumeTask(@PathVariable UUID taskId,
                                        @RequestParam(defaultValue = "skip") String mode) {
        com.unifiedmedia.cms.entity.PipelineRun run;
        try {
            run = activateForResume(taskId, mode);
        } catch (PipelineRunService.ActiveRunExistsException e) {
            // Run 正被同作业其他任务占用：若该任务确实已裁决待续跑，由持权 worker
            // 在执行结束时接手（与决策提交后的派发同一交接），此处不再制造 409 噪声。
            var current = taskRepository.findById(taskId).orElse(null);
            if (com.unifiedmedia.cms.service.RunResumeHandover.awaitsResume(current)) {
                return ResponseEntity.status(202).body(Map.of(
                        "success", true, "resumed", false, "queued", true,
                        "message", "任务已排入本次运行的续跑队列，当前执行结束后自动继续",
                        "taskId", taskId.toString(), "taskStatus", current.getStatus()));
            }
            return ResponseEntity.status(409).body(Map.of("error", "Conflict", "message", e.getMessage()));
        } catch (IllegalStateException | IllegalArgumentException e) {
            // 已经被并发请求/收割接上（任务已离开待裁决态）：恢复只执行一次，不重复派发
            var current = taskRepository.findById(taskId).orElse(null);
            if (current != null && !PipelineTaskStatus.PENDING_ARBITRATION.name().equals(current.getStatus())
                    && Set.of(PipelineTaskStatus.PENDING.name(), PipelineTaskStatus.RUNNING.name(),
                             PipelineTaskStatus.SUCCESS.name(), PipelineTaskStatus.WARN.name())
                            .contains(current.getStatus())) {
                return ResponseEntity.ok(Map.of(
                        "success", true, "alreadyResumed", true, "resumed", true,
                        "message", "任务已在继续处理，无需再次恢复",
                        "taskId", taskId.toString(), "taskStatus", current.getStatus()));
            }
            return ResponseEntity.badRequest().body(Map.of("error", "Bad Request", "message", e.getMessage()));
        }
        // ★ DEV-03.3：统一派发入口 — 提交被拒时 Run/Task 已终结，返回 503
        boolean submitted = runExecutor.dispatch("resume", run.getId(), taskId,
                () -> lifecycleManager.resumeTask(taskId, run.getId()));
        if (!submitted) {
            // ★ DEV-06C.3：taskStatus 反映终态而非硬编码 FAILED — 取消竞态时
            //   dispatch 已把 Task 收敛为 CANCELLED，此处分派发后真实状态
            String finalTaskStatus = taskRepository.findById(taskId)
                    .map(t -> t.getStatus() != null ? t.getStatus() : "FAILED")
                    .orElse("FAILED");
            return ResponseEntity.status(503).body(Map.of(
                    "error", "Service Unavailable", "message", "resume 异步任务提交被拒绝",
                    "taskId", taskId.toString(), "runId", run.getId().toString(),
                    "taskStatus", finalTaskStatus));
        }
        return ResponseEntity.ok(Map.of("success", true, "message", "PipelineTask queued for resume",
                "mode", mode, "runId", run.getId().toString()));
    }

    /** PLUGIN-03B.2 七：来源级裁决状态查询（唯一读取端点；旧 /candidates 已删除）。 */
    @GetMapping("/tasks/{taskId}/source-arbitrations")
    public ResponseEntity<?> getSourceArbitrations(@PathVariable UUID taskId) {
        var rows = sourceArbitrationRepository.findByTaskIdOrderByCreatedAtAsc(taskId);
        List<Map<String, Object>> out = new ArrayList<>();
        for (var row : rows) {
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("source", row.getSourceId());
            item.put("status", row.getStatus());
            item.put("safeSummary", row.getSafeSummary());
            item.put("decisionId",row.getId().toString());
            out.add(item);
        }
        return ResponseEntity.ok(out);
    }

    /** PLUGIN-03B 五：显式跳过当前来源（类型化 request）。 */
    /** PLUGIN-03B.2 八.5：AI 路径 —— skip 与 resume 合并为一次命令（dispatchMode=ai）。 */
    public record SkipRequest(String source, Boolean skipAll, String dispatchMode,UUID expectedDecisionId) {
        public SkipRequest(String source,Boolean skipAll,String dispatchMode) { this(source,skipAll,dispatchMode,null); }
    }

    @PostMapping("/tasks/{taskId}/skip")
    public ResponseEntity<?> skipSource(@PathVariable UUID taskId,
                                        @RequestBody SkipRequest request) {
        // ── PLUGIN-03B.2 三：状态机在命令服务单一事务内；Controller 只映射响应 ──
        boolean skipAll = request.skipAll() != null && request.skipAll();
        if (!skipAll && (request.source() == null || request.source().isBlank())) {
            return ResponseEntity.badRequest().body(Map.of("error", "Bad Request",
                    "message", "skip 需要显式 source 或 skipAll=true（不靠默认值猜测）"));
        }
        com.unifiedmedia.cms.service.SourceArbitrationCommandService.SkipResult result;
        try {
            result = skipAll
                    ? sourceArbitrationCommandService.skipAllSources(taskId,request.expectedDecisionId())
                    : sourceArbitrationCommandService.skipCurrentSource(taskId, request.source(),request.expectedDecisionId());
        } catch (com.unifiedmedia.cms.service.SourceArbitrationCommandService.SourceArbitrationNotFoundException e) {
            return ResponseEntity.status(404).body(Map.of("error", "Not Found",
                    "message", e.getMessage(), "taskId", taskId.toString()));
        } catch (IllegalStateException e) {
            // 含 SourceArbitrationConflictException（其子类）
            return ResponseEntity.status(409).body(Map.of("error", "Conflict",
                    "message", e.getMessage(), "taskId", taskId.toString()));
        } catch (IllegalArgumentException e) {
            return ResponseEntity.badRequest().body(Map.of("error", "Bad Request",
                    "message", e.getMessage()));
        }
        // 事务提交后一次性派发 resume（AI 路径由 dispatchMode=ai 指定；避免双重派发）
        String dispatchMode = "ai".equalsIgnoreCase(request.dispatchMode()) ? "ai" : "skip";
        ResumeDispatchResult dispatch = result.runId() != null
                ? dispatchResumeAfterCommit(taskId, result.runId(), dispatchMode)
                : ResumeDispatchResult.rejected("PENDING_ARBITRATION", "PENDING_ARBITRATION");
        if (!dispatch.accepted()) {
            return ResponseEntity.status(503).body(Map.of(
                    "error", "Service Unavailable",
                    "message", "来源跳过状态已保存，但恢复任务派发失败",
                    "resumed", false,
                    "dispatchAccepted", false,
                    "source", result.skippedSource() != null ? result.skippedSource() : "",
                    "skipAll", result.skipAll(),
                    "taskStatus", dispatch.taskStatus(),
                    "runStatus", dispatch.runStatus()));
        }
        return resumeAcceptedResponse(dispatch, Map.of(
                "source", result.skippedSource() != null ? result.skippedSource() : "",
                "skipAll", result.skipAll()));
    }

    @lombok.Data
    public static class SearchRequest {
        private String source;
        private String mediaType;
        private String query;
        private String title;
        private String author;
        private Integer year;
        private String externalId;
    }

    @lombok.Data
    public static class HybridSearchRequest {
        private List<String> sources;
        private String mediaType;
        private String query;
        private String title;
        private String author;
        private Integer year;
        private String externalId;
    }
}
