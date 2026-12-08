package com.unifiedmedia.cms.product;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.unifiedmedia.cms.content.SourceSelectionImageService;
import com.unifiedmedia.cms.controller.ScrapeController;
import com.unifiedmedia.cms.organizer.spi.BookMetadataPlugin;
import com.unifiedmedia.cms.pipeline.core.AssetDraft;
import com.unifiedmedia.cms.pipeline.core.Confidence;
import com.unifiedmedia.cms.pipeline.core.FieldValue;
import com.unifiedmedia.cms.pipeline.core.ScraperSearchRequest;
import com.unifiedmedia.cms.pipeline.core.ScraperSearchResult;
import com.unifiedmedia.cms.pipeline.core.SearchFieldDef;
import com.unifiedmedia.cms.pipeline.core.SourceArbitrationRequest;
import com.unifiedmedia.cms.pipeline.core.TitleMatchUtil;
import com.unifiedmedia.cms.pipeline.run.PipelineRunExecutor;
import com.unifiedmedia.cms.pipeline.run.PipelineRunService;
import com.unifiedmedia.cms.pipeline.spi.AiCapability;
import com.unifiedmedia.cms.pipeline.spi.MetadataLookupCache;
import com.unifiedmedia.cms.pipeline.spi.PluginConfigurationSpec;
import com.unifiedmedia.cms.pipeline.spi.ScraperSearchProvider;
import com.unifiedmedia.cms.plugin.InternetEvidenceExtractor;
import com.unifiedmedia.cms.plugin.InternetSearchService;
import com.unifiedmedia.cms.plugin.Pf4jPluginManager;
import com.unifiedmedia.cms.plugin.SearchProviderRegistry;
import com.unifiedmedia.cms.plugin.SourceSearchService;
import com.unifiedmedia.cms.repository.PipelineRunRepository;
import com.unifiedmedia.cms.repository.PipelineSourceArbitrationRepository;
import com.unifiedmedia.cms.repository.PipelineTaskRepository;
import com.unifiedmedia.cms.service.SourceArbitrationCommandService;
import com.unifiedmedia.cms.service.SourceArbitrationService;
import org.junit.jupiter.api.Test;
import org.springframework.http.ResponseEntity;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * G5 匹配证据一致性核对（自动整理 / 作品查询混合搜索 / 互联网补充三路径）：
 * 1. 《师尊你离我远点》：精确同名优于弱相关候选，唯一可靠结果自动采用；
 * 2. 《余生为期GL》：原词保留优先查原词再查去尾变体，自动整理与混合搜索均可命中《余生为期》；
 * 3. 《我的女友是GL》：正式书名含 GL，原样命中不被硬剥离；
 * 4. 互联网补充（InternetEvidenceExtractor）：沿用同一 0.95 核心相似度与 TitleMatchUtil.match，
 *    精确匹配可采用，近名异作（《长安十二时辰·后传》 vs 《长安十二时辰·前传》）不自动采用。
 */
class G5MatchingEvidenceConsistencyTest {

    private static BookMetadataPlugin.Declaration decl(String id, String label) {
        return new BookMetadataPlugin.Declaration(id, label, false,
                new PluginConfigurationSpec(List.of(), Set.of()), Set.of());
    }

    private static AiCapability.Model testModel() {
        return new AiCapability.Model(
                new AiCapability.ModelRef(UUID.randomUUID(), "test-model"),
                "test-service", "test-model", 65536, 4096, Set.of("json"));
    }

    @Test
    void shizunExactMatchBeatsWeakRelatedAndAutoAdopts() throws Exception {
        List<String> queried = new ArrayList<>();
        BookMetadataPlugin jjwxc = new BookMetadataPlugin() {
            @Override public String sourceId() { return "jjwxc"; }
            @Override public Declaration declaration() { return decl("jjwxc", "晋江"); }
            @Override public Result lookup(Input input) {
                queried.add(input.title());
                if ("jj-shizun-1".equals(input.externalId())) {
                    return new Result(Status.FOUND, Map.of(
                            "title", FieldValue.of("师尊你离我远点", Confidence.HIGH),
                            "author", FieldValue.of("青端", Confidence.HIGH),
                            "summary", FieldValue.of("正版师尊简介", Confidence.HIGH),
                            "externalIds", FieldValue.of(List.of(Map.of("source", "jjwxc", "identifier", "jj-shizun-1")), Confidence.HIGH)
                    ), null, true, List.of(), null);
                }
                var exact = new SourceArbitrationRequest.CandidateSummary(
                        "jjwxc", "jj-shizun-1", "师尊你离我远点", List.of("青端"),
                        "正版师尊简介", null, null, null, null, null, null, "完结", List.of("仙侠"), List.of());
                var weak = new SourceArbitrationRequest.CandidateSummary(
                        "jjwxc", "jj-weak-2", "师尊你离我远点之穿书番外合集", List.of("路人甲"),
                        "弱相关同人", null, null, null, null, null, null, "连载", List.of(), List.of());
                return new Result(Status.NEEDS_SELECTION, Map.of(), null, false, List.of(),
                        new SourceArbitrationRequest("jjwxc", input.title(), input.author(), 2,
                                List.of("师尊你离我远点", "师尊你离我远点之穿书番外合集"),
                                TitleMatchUtil.MatchReason.MULTIPLE_MATCHES, List.of(exact, weak)));
            }
        };

        var plugins = mock(Pf4jPluginManager.class);
        when(plugins.captureBookMetadata()).thenReturn(Map.of(
                "jjwxc", new Pf4jPluginManager.MetadataCapability("p-jj", "1", jjwxc)));

        var stage = new BookMetadataStage(plugins);
        var plan = stage.plan(List.of("jjwxc"));
        var saved = new ArrayList<BookMetadataStage.RecordedSource>();
        var result = stage.execute(plan,
                src -> new BookMetadataPlugin.Input("师尊你离我远点", "青端", null, null, MetadataLookupCache.none(), () -> null, () -> {}),
                (s, r) -> saved.add(new BookMetadataStage.RecordedSource(s, r)), () -> {});

        assertThat(result.needsSelection()).isFalse();
        assertThat(result.sources()).hasSize(1);
        assertThat(result.sources().get(0).result().status()).isEqualTo(BookMetadataPlugin.Status.FOUND);
        assertThat(result.sources().get(0).result().fields().get("title").value()).isEqualTo("师尊你离我远点");
        assertThat(queried).contains("师尊你离我远点");
    }

    @Test
    void hybridSearchHandlesYuShengWeiQiGlVariantAndRealGlTitleVerbatim() throws Exception {
        SearchProviderRegistry registry = mock(SearchProviderRegistry.class);
        SourceSearchService searchService = mock(SourceSearchService.class);
        ProductService productService = mock(ProductService.class);
        when(productService.organizerSettings()).thenReturn(Map.of(
                "capabilities", Map.of("metadata.jjwxc", true)));

        ScraperSearchProvider jjwxcProvider = new ScraperSearchProvider() {
            @Override public String getSource() { return "jjwxc"; }
            @Override public String getLabel() { return "晋江"; }
            @Override public Set<String> getSupportedMediaTypes() { return Set.of("Book"); }
            @Override public List<SearchFieldDef> getSearchFields() { return List.of(); }
            @Override public List<ScraperSearchResult> search(ScraperSearchRequest request) { return List.of(); }
        };
        when(registry.getProvidersByMediaType("Book")).thenReturn(List.of(jjwxcProvider));

        List<String> jjwxcQueries = new ArrayList<>();
        when(searchService.search(any(), any())).thenAnswer(inv -> {
            ScraperSearchRequest req = inv.getArgument(1);
            String q = req.getTitle() != null ? req.getTitle() : req.getQuery();
            jjwxcQueries.add(q);
            if ("余生为期".equals(q)) {
                AssetDraft d = new AssetDraft();
                d.setTitle("余生为期");
                return List.of(new ScraperSearchResult("jjwxc", "3676002", null, d, null, Map.of(), List.of()));
            }
            if ("我的女友是GL".equals(q)) {
                AssetDraft d = new AssetDraft();
                d.setTitle("我的女友是GL");
                return List.of(new ScraperSearchResult("jjwxc", "9001001", null, d, null, Map.of(), List.of()));
            }
            return List.of();
        });

        ScrapeController controller = new ScrapeController(
                registry,
                mock(PipelineRunService.class),
                mock(PipelineRunExecutor.class),
                mock(PipelineTaskRepository.class),
                mock(PipelineRunRepository.class),
                mock(SourceArbitrationService.class),
                mock(PipelineSourceArbitrationRepository.class),
                mock(SourceArbitrationCommandService.class),
                new ObjectMapper(),
                mock(BookTaskResumption.class),
                mock(SourceSelectionImageService.class),
                searchService);
        ReflectionTestUtils.setField(controller, "productService", productService);

        // 1. 《余生为期GL》：先查原词余生为期GL，未命中再查变体余生为期并命中
        ScrapeController.HybridSearchRequest glReq = new ScrapeController.HybridSearchRequest();
        glReq.setTitle("余生为期GL");
        glReq.setAuthor("闵然");
        ResponseEntity<?> glResp = controller.hybridSearch(glReq);
        assertThat(glResp.getStatusCode().value()).isEqualTo(200);
        @SuppressWarnings("unchecked")
        Map<String, Object> glBody = (Map<String, Object>) glResp.getBody();
        @SuppressWarnings("unchecked")
        List<ScraperSearchResult> glResults = (List<ScraperSearchResult>) glBody.get("results");
        assertThat(glResults).hasSize(1);
        assertThat(glResults.get(0).getExternalId()).isEqualTo("3676002");
        assertThat(jjwxcQueries).containsExactly("余生为期GL", "余生为期");

        // 2. 《我的女友是GL》：正式书名含 GL，原词直接命中不剥离
        jjwxcQueries.clear();
        ScrapeController.HybridSearchRequest realGlReq = new ScrapeController.HybridSearchRequest();
        realGlReq.setTitle("我的女友是GL");
        ResponseEntity<?> realGlResp = controller.hybridSearch(realGlReq);
        assertThat(realGlResp.getStatusCode().value()).isEqualTo(200);
        @SuppressWarnings("unchecked")
        Map<String, Object> realGlBody = (Map<String, Object>) realGlResp.getBody();
        @SuppressWarnings("unchecked")
        List<ScraperSearchResult> realGlResults = (List<ScraperSearchResult>) realGlBody.get("results");
        assertThat(realGlResults).hasSize(1);
        assertThat(realGlResults.get(0).getAssetDraft().getTitle()).isEqualTo("我的女友是GL");
        assertThat(jjwxcQueries).containsExactly("我的女友是GL");
    }

    @Test
    void internetExtractorAppliesConsistentIdentityCredibilityThreshold() {
        var extractor = new InternetEvidenceExtractor(new ObjectMapper());
        AiCapability.Session exactSession = new AiCapability.Session() {
            @Override public AiCapability.Model model() { return testModel(); }
            @Override public AiCapability.Result complete(AiCapability.Request request, AiCapability.Cancellation cancellation) {
                String json = """
                        {"candidates":[{"fields":[
                          {"name":"title","value":"师尊你离我远点","evidence":[{"sourceId":"s1","quote":"《师尊你离我远点》作者：青端"}]},
                          {"name":"author","value":"青端","evidence":[{"sourceId":"s1","quote":"《师尊你离我远点》作者：青端"}]}
                        ]}]}
                        """;
                return new AiCapability.Result(json, new AiCapability.Usage(10L, 10L, 20L), "stop", 5L);
            }
            @Override public void close() {}
        };
        var exactReport = extractor.extract(
                new InternetEvidenceExtractor.Identity("师尊你离我远点", "青端"),
                List.of(new InternetSearchService.Result(
                        "师尊你离我远点",
                        "https://www.jjwxc.net/onebook.php?novelid=12345",
                        "《师尊你离我远点》作者：青端，修仙作品简介。",
                        List.of(), List.of())),
                exactSession, () -> false);
        assertThat(exactReport.status()).isEqualTo(InternetEvidenceExtractor.Status.MATCHED);
        assertThat(exactReport.patch().fields().get("title").value()).isEqualTo("师尊你离我远点");

        // 近名异作反例：《长安十二时辰·前传》 vs 仅返回《长安十二时辰·后传》（相似度 0.875 < 0.95）不得自动 MATCHED
        AiCapability.Session nearTitleSession = new AiCapability.Session() {
            @Override public AiCapability.Model model() { return testModel(); }
            @Override public AiCapability.Result complete(AiCapability.Request request, AiCapability.Cancellation cancellation) {
                String json = """
                        {"candidates":[{"fields":[
                          {"name":"title","value":"长安十二时辰·后传","evidence":[{"sourceId":"s1","quote":"《长安十二时辰·后传》作者：马伯庸"}]},
                          {"name":"author","value":"马伯庸","evidence":[{"sourceId":"s1","quote":"《长安十二时辰·后传》作者：马伯庸"}]}
                        ]}]}
                        """;
                return new AiCapability.Result(json, new AiCapability.Usage(10L, 10L, 20L), "stop", 5L);
            }
            @Override public void close() {}
        };
        var nearReport = extractor.extract(
                new InternetEvidenceExtractor.Identity("长安十二时辰·前传", "马伯庸"),
                List.of(new InternetSearchService.Result(
                        "长安十二时辰·后传",
                        "https://book.douban.com/subject/12345/",
                        "《长安十二时辰·后传》作者：马伯庸，续作简介。",
                        List.of(), List.of())),
                nearTitleSession, () -> false);
        assertThat(nearReport.status()).isNotEqualTo(InternetEvidenceExtractor.Status.MATCHED);
    }
}
