package com.unifiedmedia.cms.product;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.unifiedmedia.cms.entity.Asset;
import com.unifiedmedia.cms.entity.MediaLibrary;
import com.unifiedmedia.cms.entity.MediaLibraryDirectory;
import com.unifiedmedia.cms.entity.StorageNode;
import com.unifiedmedia.cms.pipeline.fetch.RemoteArtifactDownloader;
import com.unifiedmedia.cms.pipeline.fetch.RemoteFetchException;
import com.unifiedmedia.cms.repository.AssetAttachmentRepository;
import com.unifiedmedia.cms.repository.AssetRepository;
import com.unifiedmedia.cms.repository.MediaLibraryDirectoryRepository;
import com.unifiedmedia.cms.repository.MediaLibraryRepository;
import com.unifiedmedia.cms.repository.PipelineTaskRepository;
import com.unifiedmedia.cms.repository.StorageNodeRepository;
import com.unifiedmedia.cms.service.PipelineJobService;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.TestContext;
import org.springframework.test.context.TestExecutionListeners;
import org.springframework.test.context.support.AbstractTestExecutionListener;
import org.springframework.test.web.servlet.MockMvc;

import java.net.InetAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.DriverManager;
import java.util.Arrays;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * 第二批并行 · 工作线 5（B/F 来源）：
 * 1) 真实试搜（qimao-scraper《盖世神医》、changpei-scraper《十世禅》）→ 样书预演 → 正式整理采用（元数据 + 封面入库）→ 结果反馈；
 * 2) 复验《轻舔丝绒》（豆瓣）与《余生为期》（晋江）封面在本机下载边界下的真实解析与失败原因码证据。
 */
@EnabledIfSystemProperty(named = "novel.sources.live", matches = "true")
@SpringBootTest(classes = com.unifiedmedia.cms.UnifiedMediaCmsApplication.class, webEnvironment = SpringBootTest.WebEnvironment.MOCK)
@AutoConfigureMockMvc
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
@TestExecutionListeners(listeners = Track5SourceAdoptionAndFeedbackIntegrationTest.Cleanup.class,
        mergeMode = TestExecutionListeners.MergeMode.MERGE_WITH_DEFAULTS)
class Track5SourceAdoptionAndFeedbackIntegrationTest {

    static final String ADMIN = System.getenv().getOrDefault("IT_ADMIN_URL", "jdbc:postgresql://localhost:5432/postgres");
    static final String USER = System.getenv().getOrDefault("IT_ADMIN_USERNAME", System.getProperty("user.name"));
    static final String PASSWORD = System.getenv().getOrDefault("IT_ADMIN_PASSWORD", "");
    static final String DB = "track5_sources_it_" + UUID.randomUUID().toString().replace("-", "").substring(0, 10);
    static final Path tempRoot;

    static {
        try {
            tempRoot = Files.createTempDirectory("cms-track5-it-").toRealPath();
            try (var c = DriverManager.getConnection(ADMIN, USER, PASSWORD); var s = c.createStatement()) {
                s.execute("CREATE DATABASE " + DB);
            }
            Runtime.getRuntime().addShutdownHook(new Thread(Track5SourceAdoptionAndFeedbackIntegrationTest::drop));
        } catch (Exception e) {
            throw new ExceptionInInitializerError(e);
        }
    }

    static void drop() {
        try (var c = DriverManager.getConnection(ADMIN, USER, PASSWORD); var s = c.createStatement()) {
            s.execute("DROP DATABASE IF EXISTS " + DB + " WITH (FORCE)");
        } catch (Exception ignored) {}
    }

    static class Cleanup extends AbstractTestExecutionListener {
        @Override public void afterTestClass(TestContext tc) { drop(); }
    }

    @DynamicPropertySource
    static void props(DynamicPropertyRegistry r) {
        r.add("spring.datasource.url", () -> ADMIN.substring(0, ADMIN.lastIndexOf('/') + 1) + DB);
        r.add("spring.datasource.username", () -> USER);
        r.add("spring.datasource.password", () -> PASSWORD);
        r.add("cms.security.secrets.master-key", () -> Base64.getEncoder().encodeToString(new byte[32]));
        r.add("cms.content.root", () -> tempRoot.resolve("content").toString());
        r.add("cms.resources.temporary-root", () -> tempRoot.resolve("tmp").toString());
        r.add("cms.plugin.dir", () -> {
            try { return com.unifiedmedia.cms.plugin.PluginTestCatalog.stageBuiltPlugins(tempRoot.resolve("plugins")).toString(); }
            catch (Exception e) { throw new RuntimeException(e); }
        });
        r.add("cms.organizer.automation-enabled", () -> "false");
        r.add("cms.maintenance.enabled", () -> "false");
        r.add("cms.conversions.refresh.enabled", () -> "false");
        r.add("cms.covers.refresh.enabled", () -> "false");
    }

    @Autowired MockMvc mockMvc;
    @Autowired ObjectMapper objectMapper;
    @Autowired ProductService productService;
    @Autowired BuiltInProductCatalog productCatalog;
    @Autowired PipelineJobService jobService;
    @Autowired PipelineTaskRepository taskRepository;
    @Autowired StorageNodeRepository storageNodes;
    @Autowired MediaLibraryRepository libraries;
    @Autowired MediaLibraryDirectoryRepository libraryDirs;
    @Autowired AssetRepository assets;
    @Autowired AssetAttachmentRepository attachments;
    @Autowired RemoteArtifactDownloader downloader;

    @Test
    void testSearchSamplePreviewFormalAdoptionAndCoverFailureEvidence() throws Exception {
        var localNode = storageNodes.findAll().stream()
                .filter(n -> "LOCAL".equalsIgnoreCase(n.getProviderType()))
                .findFirst()
                .orElseGet(() -> storageNodes.saveAndFlush(StorageNode.builder()
                        .name("T5本地").providerType("LOCAL").connectionConfig("{}").build()));
        localNode.setAutoSwitchThreshold(0L);
        storageNodes.saveAndFlush(localNode);

        Path libRoot = Files.createDirectories(tempRoot.resolve("lib-t5")).toRealPath();
        var lib = libraries.saveAndFlush(MediaLibrary.builder()
                .name("T5来源验收库-" + UUID.randomUUID().toString().substring(0, 6))
                .allowedMediaTypes(List.of("BOOK")).metadataRetention("LONG_TERM")
                .localMetadataRoot(tempRoot.resolve("meta-t5").toString()).build());
        libraryDirs.saveAndFlush(MediaLibraryDirectory.builder()
                .libraryId(lib.getId()).storageNodeId(localNode.getId())
                .rootPath(libRoot.toString()).role("MEDIA_FORMAL").displayName("正式位").build());

        // 1) 真实试搜：七猫《盖世神医》 & 长佩《十世禅》
        String qimaoSearchJson = mockMvc.perform(post("/api/plugins/qimao-scraper/nodes/QimaoMetadataSource/configuration/search")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("query", Map.of("title", "盖世神医", "author", "狐颜乱语")))))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
        JsonNode qimaoResults = objectMapper.readTree(qimaoSearchJson);
        assertThat(qimaoResults.isArray()).isTrue();
        assertThat(qimaoResults.size()).isGreaterThanOrEqualTo(1);
        String qimaoTitle = qimaoResults.get(0).path("assetDraft").path("title").asText();
        assertThat(qimaoTitle).contains("盖世神医");

        String changpeiSearchJson = mockMvc.perform(post("/api/plugins/changpei-scraper/nodes/ChangpeiMetadataSource/configuration/search")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("query", Map.of("title", "十世禅", "author", "争教销魂")))))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
        JsonNode changpeiResults = objectMapper.readTree(changpeiSearchJson);
        assertThat(changpeiResults.isArray()).isTrue();
        assertThat(changpeiResults.size()).isGreaterThanOrEqualTo(1);
        assertThat(changpeiResults.get(0).path("assetDraft").path("title").asText()).contains("十世禅");

        // 2) 样书预演（路径规则与试搜结果联动）
        String previewJson = mockMvc.perform(post("/api/storage-routings/preview")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "mediaCategory", "BOOK",
                                "libraryId", lib.getId().toString(),
                                "title", qimaoTitle,
                                "author", "狐颜乱语",
                                "fileName", "盖世神医.txt"))))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
        JsonNode previewNode = objectMapper.readTree(previewJson);
        assertThat(previewNode.get("relativePath").asText()).contains("盖世神医");

        // 3) 正式整理采用（七猫来源启用，关闭其他慢来源，真实拉取资料与封面并入库）
        Path inDir = Files.createDirectories(tempRoot.resolve("in-qimao")).toRealPath();
        Path sampleBook = inDir.resolve("盖世神医.txt");
        Files.writeString(sampleBook, "书名：盖世神医\n作者：狐颜乱语\n\n第一章 医术初显\n这是用于验证七猫来源正式采用的样本正文。", StandardCharsets.UTF_8);

        Map<String, Object> caps = new java.util.LinkedHashMap<>();
        caps.put("analysis.ai", false);
        for (var src : productCatalog.sources()) {
            caps.put(src.capabilityId(), src.capabilityId().toLowerCase().contains("qimao"));
        }
        productService.saveOrganizerSettings(Map.of("capabilities", caps, "retries", 0, "exhausted", "continue"));
        var sub = productService.submit("novel-organizer", new ProductJobRequest(
                "T5-七猫正式采用",
                new ProductJobRequest.StoragePath(localNode.getId(), inDir.toString()),
                caps, Map.of(), List.of(sampleBook.toString()), Map.of(), null, null,
                new ProductJobRequest.StoragePath(localNode.getId(), libRoot.toString()), "COPY"));
        jobService.executeRun(sub.runId());

        var task = taskRepository.findByRunIdOrderByCreatedAtAsc(sub.runId()).get(0);
        assertThat(task.getStatus()).withFailMessage("status=%s err=%s outcome=%s",
                task.getStatus(), task.getErrorMessage(), task.getOrganizationOutcome()).isIn("SUCCESS", "WARN");
        Asset adopted = assets.findById(task.getAssetId()).orElseThrow();
        String detailJson = mockMvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders
                        .get("/api/assets/{id}/detail", adopted.getId()))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
        JsonNode detailNode = objectMapper.readTree(detailJson);
        String adoptedSummary = detailNode.path("effectiveSummary").asText(
                detailNode.path("summary").asText(""));
        assertThat(adoptedSummary).as("七猫来源应正式写入作品详情简介: %s", detailJson).isNotBlank();
        assertThat(detailJson).contains("\"source\":\"qimao\"").contains("195958");
        var coverCount = attachments.findByAssetId(adopted.getId()).stream()
                .filter(a -> "COVER".equalsIgnoreCase(a.getAttachmentRole())).count();
        var metaOutcome = (Map<?, ?>) task.getOrganizationOutcome().get("metadata");
        var coverOutcome = (Map<?, ?>) task.getOrganizationOutcome().get("covers");
        assertThat(metaOutcome).isNotNull();
        assertThat(coverOutcome).isNotNull();
        System.out.printf("TRACK5_ADOPTION_OK qimao_search=%d changpei_search=%d asset=%s descLen=%d covers=%d coverOutcome=%s metaSources=%s%n",
                qimaoResults.size(), changpeiResults.size(), adopted.getId(),
                adoptedSummary.length(), coverCount, coverOutcome, metaOutcome.get("sources"));

        // 4) 复验《轻舔丝绒》（豆瓣）、《余生为期》（晋江）及七猫/长佩封面下载边界证据
        recordCoverEvidence("轻舔丝绒(豆瓣)", "img3.doubanio.com",
                "https://img3.doubanio.com/view/subject/l/public/s27209412.jpg");
        recordCoverEvidence("余生为期(晋江)", "i9-static.jjwxc.net",
                "https://i9-static.jjwxc.net/novelimage.php?novelid=5349593");
        recordCoverEvidence("盖世神医(七猫)", "cdn.qimao.com",
                "https://cdn.qimao.com/bookimg/zww/upload/readerCover/68/203050_360x480.jpg?time=1607394498");
        recordCoverEvidence("十世禅(长佩)", "resourcecp-cdn.gongzicp.com",
                "https://resourcecp-cdn.gongzicp.com/uploads/20230209/0c7e738c5a05b930cd430a266aa8d41c74.jpg?x-oss-process=style/original");
    }

    private void recordCoverEvidence(String label, String host, String url) {
        String resolved;
        try {
            resolved = Arrays.stream(InetAddress.getAllByName(host)).map(InetAddress::getHostAddress).toList().toString();
        } catch (Exception dnsEx) {
            resolved = "DNS_ERROR:" + dnsEx.getMessage();
        }
        try {
            var artifact = downloader.download(url);
            System.out.printf("TRACK5_COVER_EVIDENCE label=%s host=%s ips=%s result=OK bytes=%d%n",
                    label, host, resolved, artifact.sizeBytes());
        } catch (RemoteFetchException blocked) {
            System.out.printf("TRACK5_COVER_EVIDENCE label=%s host=%s ips=%s result=BLOCKED reason=%s msg=%s%n",
                    label, host, resolved, blocked.codeName(), blocked.getMessage());
        } catch (Exception other) {
            System.out.printf("TRACK5_COVER_EVIDENCE label=%s host=%s ips=%s result=ERROR msg=%s%n",
                    label, host, resolved, other.getMessage());
        }
    }
}
