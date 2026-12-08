package com.unifiedmedia.cms.content;

import com.unifiedmedia.cms.entity.*;
import com.unifiedmedia.cms.repository.*;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.mock.mockito.SpyBean;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.web.servlet.MockMvc;
import java.nio.file.*;
import java.sql.DriverManager;
import java.util.*;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

/** Actual upload/controller, PostgreSQL, LOCAL publication and durable reclamation. No external data. */
@SpringBootTest @AutoConfigureMockMvc
@org.springframework.test.annotation.DirtiesContext(classMode=org.springframework.test.annotation.DirtiesContext.ClassMode.AFTER_CLASS)
@org.springframework.test.context.TestExecutionListeners(
    listeners=ManualAttachmentPublicationIntegrationTest.DatabaseCleanupListener.class,
    mergeMode=org.springframework.test.context.TestExecutionListeners.MergeMode.MERGE_WITH_DEFAULTS)
class ManualAttachmentPublicationIntegrationTest {
    static final String ADMIN=System.getenv().getOrDefault("IT_ADMIN_URL","jdbc:postgresql://localhost:5432/postgres");
    static final String USER=System.getenv().getOrDefault("IT_ADMIN_USERNAME",System.getProperty("user.name"));
    static final String PASSWORD=System.getenv().getOrDefault("IT_ADMIN_PASSWORD","");
    static final String DB="manual_attachment_it_"+UUID.randomUUID().toString().replace("-","").substring(0,10);
    static final Path ROOT;
    static {
        try {
            ROOT=Files.createTempDirectory("cms-manual-attachment-it-");
            com.unifiedmedia.cms.plugin.PluginTestCatalog.stageBuiltPlugins(ROOT.resolve("plugins"));
            try(var c=DriverManager.getConnection(ADMIN,USER,PASSWORD);var s=c.createStatement()) { s.execute("CREATE DATABASE "+DB); }
            Runtime.getRuntime().addShutdownHook(new Thread(ManualAttachmentPublicationIntegrationTest::drop));
        } catch(Exception failure) { throw new IllegalStateException("无法创建隔离附件测试环境",failure); }
    }
    @DynamicPropertySource static void properties(DynamicPropertyRegistry r) {
        r.add("spring.datasource.url",()->ADMIN.substring(0,ADMIN.lastIndexOf('/')+1)+DB);
        r.add("spring.datasource.username",()->USER);r.add("spring.datasource.password",()->PASSWORD);
        r.add("cms.content.root",()->ROOT.resolve("managed").toString());
        r.add("cms.plugin.dir",()->ROOT.resolve("plugins").toString());
        r.add("cms.organizer.automation-enabled",()->"false");
        r.add("cms.conversions.refresh.enabled",()->"false");
        r.add("cms.covers.refresh.enabled",()->"false");
        r.add("cms.resources.temporary-root",()->ROOT.resolve("temporary").toString());
        r.add("cms.security.secrets.master-key",()->"");
    }
    static void drop() {
        try(var c=DriverManager.getConnection(ADMIN,USER,PASSWORD);var s=c.createStatement()) { s.execute("DROP DATABASE IF EXISTS "+DB+" WITH (FORCE)"); }
        catch(Exception ignored) { }
    }
    public static class DatabaseCleanupListener extends org.springframework.test.context.support.AbstractTestExecutionListener {
        // Reverse listener order closes the Spring context before dropping its database.
        @Override public int getOrder() {return 2500;}
        @Override public void afterTestClass(org.springframework.test.context.TestContext context) throws Exception {close();}
    }
    static void close() throws Exception {
        drop();try(var paths=Files.walk(ROOT)) { for(var path:paths.sorted(Comparator.reverseOrder()).toList()) Files.deleteIfExists(path); }
    }
    @Autowired MockMvc mvc;
    @Autowired AssetRepository assets;
    @SpyBean AssetAttachmentRepository attachments;
    @Autowired TrashFileRepository trash;
    @Autowired ManagedResourceCleanup cleanup;
    @Autowired AppSettingRepository settings;
    @Autowired StorageNodeRepository nodes;
    @Autowired com.unifiedmedia.cms.service.StorageService storageService;
    @Autowired com.unifiedmedia.cms.product.ProductService products;
    @Autowired com.unifiedmedia.cms.pipeline.run.PipelineRunExecutor runExecutor;
    @Autowired PipelineRunRepository runs;
    @Autowired PipelineTaskRepository tasks;
    @Autowired AssetFileRepository files;
    @Autowired BookWorkMetadataRepository workMetadata;
    Asset asset;
    final Map<UUID,String> downloadUrls=new HashMap<>();
    static final byte[] PNG=Base64.getDecoder().decode("iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAYAAAAfFcSJAAAADUlEQVQIHWP4z8DwHwAFgAI/ScL2aQAAAABJRU5ErkJggg==");
    @BeforeEach void seed() {
        settings.findBySettingKey(BookContentLocation.SETTING_KEY).ifPresent(settings::delete);settings.flush();
        asset=assets.saveAndFlush(Asset.builder().title("人工封面作品").mediaType("BOOK").automationLocked(true)
                .lockedFields(new HashSet<>(Set.of("coverUrl"))).build());
    }

    @Test void changingGlobalLocationOnlyAffectsNewResourcesAndDefaultCanBeRestored() throws Exception {
        UUID oldId=upload("COVER");var old=attachments.findById(oldId).orElseThrow();
        String oldPath=old.getRelativePath();
        var target=nodes.saveAndFlush(StorageNode.builder().name("新的资源连接").providerType("LOCAL").connectionConfig("{}").build());
        Path next=Files.createDirectories(ROOT.resolve("custom-resource"));
        mvc.perform(put("/api/settings/resource-location").contentType("application/json")
                .content(new com.fasterxml.jackson.databind.ObjectMapper().writeValueAsString(Map.of("useDefault",false,"storageNodeId",target.getId(),"path",next.toString()))))
                .andExpect(status().isOk()).andExpect(jsonPath("$.current.overridden").value(true));
        assertThat(nodes.hasResourceReferences(target.getId())).isTrue();
        assertThatThrownBy(()->storageService.deleteNode(target.getId())).isInstanceOf(org.springframework.web.server.ResponseStatusException.class);
        UUID newer=upload("COVER", "new-cover.png",alternatePng());var latest=attachments.findById(newer).orElseThrow();
        assertThat(latest.getStorageNode().getId()).isEqualTo(target.getId());
        assertThat(Path.of(latest.getRelativePath())).startsWith(next);
        assertThat(attachments.findById(oldId).orElseThrow().getRelativePath()).isEqualTo(oldPath);
        assertThat(Files.readAllBytes(Path.of(oldPath))).isEqualTo(PNG);
        mvc.perform(put("/api/settings/resource-location").contentType("application/json").content("{\"useDefault\":true}"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.current.overridden").value(false));
        assertThat(settings.findBySettingKey(BookContentLocation.SETTING_KEY)).isEmpty();
        assertThat(Files.readAllBytes(Path.of(latest.getRelativePath()))).isEqualTo(alternatePng());
        UUID restored=upload("ILLUSTRATION");
        assertThat(Path.of(attachments.findById(restored).orElseThrow().getRelativePath())).startsWith(ROOT.resolve("managed"));
    }

    @Test void resourceLocationRejectsReadonlyMissingDirectoryAndMalformedPersistedConfigWithoutGuessing() throws Exception {
        var readOnly=nodes.saveAndFlush(StorageNode.builder().name("只读位置").providerType("LOCAL").isReadonly(true).connectionConfig("{}").build());
        mvc.perform(put("/api/settings/resource-location").contentType("application/json")
                .content(new com.fasterxml.jackson.databind.ObjectMapper().writeValueAsString(Map.of("useDefault",false,"storageNodeId",readOnly.getId(),"path",ROOT.toString()))))
                .andExpect(status().isBadRequest());
        var writable=nodes.saveAndFlush(StorageNode.builder().name("可写位置").providerType("LOCAL").connectionConfig("{}").build());
        mvc.perform(put("/api/settings/resource-location").contentType("application/json")
                .content(new com.fasterxml.jackson.databind.ObjectMapper().writeValueAsString(Map.of("useDefault",false,"storageNodeId",writable.getId(),"path",ROOT.resolve("not-created").toString()))))
                .andExpect(status().isBadRequest());
        assertThat(settings.findBySettingKey(BookContentLocation.SETTING_KEY)).isEmpty();
        settings.saveAndFlush(AppSetting.builder().settingKey(BookContentLocation.SETTING_KEY).settingValue("[]").build());
        mvc.perform(get("/api/settings/resource-location")).andExpect(status().isConflict());
        mvc.perform(put("/api/settings/resource-location").contentType("application/json").content("{\"useDefault\":true}"))
                .andExpect(status().isOk());
        assertThat(settings.findBySettingKey(BookContentLocation.SETTING_KEY)).isEmpty();
    }

    @Test void queuedOrganizerUsesFrozenResourceLocationAfterGlobalSettingChanges() throws Exception {
        var inputNode=nodes.saveAndFlush(StorageNode.builder().name("隔离小说来源").providerType("LOCAL").connectionConfig("{}").build());
        Path input=Files.createDirectories(ROOT.resolve("queued-input"));
        Files.writeString(input.resolve("位置快照测试.txt"),"书名：位置快照测试\n作者：试用作者\n第一章 初见\n保存到提交时的位置。\n");
        var submitted=products.submit("novel-organizer",new com.unifiedmedia.cms.product.ProductJobRequest(null,
                new com.unifiedmedia.cms.product.ProductJobRequest.StoragePath(inputNode.getId(),input.toString()),
                Map.of("analysis.ai",false,"metadata.jjwxc",false,"metadata.douban",false)));
        var target=nodes.saveAndFlush(StorageNode.builder().name("之后的新位置").providerType("LOCAL").connectionConfig("{}").build());
        Path next=Files.createDirectories(ROOT.resolve("later-location"));
        mvc.perform(put("/api/settings/resource-location").contentType("application/json")
                .content(new com.fasterxml.jackson.databind.ObjectMapper().writeValueAsString(Map.of("useDefault",false,"storageNodeId",target.getId(),"path",next.toString()))))
                .andExpect(status().isOk());
        runExecutor.executeRun(submitted.runId());
        org.awaitility.Awaitility.await().atMost(java.time.Duration.ofSeconds(30)).untilAsserted(()->
                assertThat(runs.findById(submitted.runId()).orElseThrow().getStatus().name()).isEqualTo("SUCCESS"));
        var task=tasks.findAll().stream().filter(t->submitted.runId().equals(t.getRunId())).findFirst().orElseThrow();
        var body=files.findByAssetId(task.getAssetId()).stream().filter(f->"BOOK_DOCUMENT".equals(f.getPublicationPurpose())).findFirst().orElseThrow();
        assertThat(Path.of(body.getRemotePath())).startsWith(ROOT.resolve("managed"));
        assertThat(body.getStorageNodeId()).isNotEqualTo(target.getId());
        assertThat(runs.findById(submitted.runId()).orElseThrow().getBookPlan().toString())
                .contains(ROOT.resolve("managed").toString());
    }
    static byte[] alternatePng() throws Exception {
        var image=new java.awt.image.BufferedImage(2,2,java.awt.image.BufferedImage.TYPE_INT_RGB);
        image.setRGB(0,0,0xffffff);var output=new java.io.ByteArrayOutputStream();
        javax.imageio.ImageIO.write(image,"png",output);return output.toByteArray();
    }
    UUID upload(String role) throws Exception {return upload(role,"fixture.png",PNG);}
    UUID upload(String role,String name,byte[] bytes) throws Exception {
        var response=mvc.perform(multipart("/api/attachments/upload")
                        .file(new MockMultipartFile("file",name,"application/octet-stream",bytes))
                        .param("assetId",asset.getId().toString()).param("role",role))
                .andExpect(status().isOk()).andReturn();
        var json=new com.fasterxml.jackson.databind.ObjectMapper().readTree(response.getResponse().getContentAsString());
        UUID id=UUID.fromString(json.get("id").asText());
        downloadUrls.put(id,json.get("proxyUrl").asText());
        return id;
    }
    @Test void uploadUsesManagedRootPreservesManualPrimaryAndAllowsLockedHumanChoice() throws Exception {
        UUID first=upload("COVER"),second=upload("COVER","second.png",alternatePng());
        var a=attachments.findById(first).orElseThrow();var b=attachments.findById(second).orElseThrow();
        assertThat(Path.of(a.getRelativePath())).startsWith(ROOT.resolve("managed"));
        assertThat(Files.readAllBytes(Path.of(a.getRelativePath()))).isEqualTo(PNG);
        assertThat(a.getIsPrimary()).isTrue();assertThat(b.getIsPrimary()).isFalse();
        assertThat(a.getContentHash()).isNotBlank();assertThat(a.getMimeType()).isEqualTo("image/png");
        mvc.perform(post("/api/attachments/{id}/set-primary",second)).andExpect(status().isOk());
        assertThat(workMetadata.findById(asset.getId()).orElseThrow().getCoverAttachmentId()).isEqualTo(second);
        mvc.perform(get("/api/attachments/asset/{id}",asset.getId()))
                .andExpect(jsonPath("$[?(@.isPrimary == true)].id").value(org.hamcrest.Matchers.contains(second.toString())));
        mvc.perform(get("/api/assets/{id}/detail",asset.getId()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.attachments[?(@.isPrimary == true)].id").value(org.hamcrest.Matchers.contains(second.toString())));
        assertThat(assets.findById(asset.getId()).orElseThrow().getAutomationLocked()).isTrue();
        assertThat(downloadUrls.get(second)).startsWith("/api/vfs/proxy");
        mvc.perform(get(java.net.URI.create(downloadUrls.get(second)))).andExpect(status().isOk()).andExpect(content().bytes(alternatePng()));
        mvc.perform(delete("/api/attachments/{id}",first)).andExpect(status().isOk());
        var queued=trash.findAll().stream().filter(t->a.getRelativePath().equals(t.getFilePath()) && "PENDING".equals(t.getStatus())).findFirst().orElseThrow();
        assertThat(cleanup.reclaim(queued.getId())).isTrue();
        assertThat(Files.exists(Path.of(a.getRelativePath()))).isFalse();assertThat(Files.exists(Path.of(b.getRelativePath()))).isTrue();
    }
    @Test void databaseFailureLeavesRecoverableResourceWithoutAttachmentOrCoverMutation() throws Exception {
        doThrow(new org.springframework.dao.DataIntegrityViolationException("fixture-private-sql"))
                .when(attachments).saveAndFlush(any(AssetAttachment.class));
        mvc.perform(multipart("/api/attachments/upload").file(new MockMultipartFile("file","fixture.png","image/png",PNG))
                .param("assetId",asset.getId().toString()).param("role","COVER")).andExpect(status().isInternalServerError());
        assertThat(attachments.findByAssetId(asset.getId())).isEmpty();
        assertThat(assets.findById(asset.getId()).orElseThrow().getCoverUrl()).isNull();
        var queued=trash.findAll().stream().filter(t->asset.getId().equals(t.getPublicationOwnerAssetId()) && "PENDING".equals(t.getStatus())).findFirst().orElseThrow();
        assertThat(Files.readAllBytes(Path.of(queued.getFilePath()))).isEqualTo(PNG);
        assertThat(cleanup.reclaim(queued.getId())).isTrue();assertThat(Files.exists(Path.of(queued.getFilePath()))).isFalse();
    }
    @Test void invalidRoleAndEmptyFileDoNotWriteAnyFormalResource() throws Exception {
        long before=trash.count();
        mvc.perform(multipart("/api/attachments/upload").file(new MockMultipartFile("file","fixture.png","image/png",PNG))
                .param("assetId",asset.getId().toString()).param("role","ORIGINAL_SOURCE")).andExpect(status().isBadRequest());
        mvc.perform(multipart("/api/attachments/upload").file(new MockMultipartFile("file","fixture.png","image/png",new byte[0]))
                .param("assetId",asset.getId().toString()).param("role","COVER")).andExpect(status().isBadRequest());
        assertThat(trash.count()).isEqualTo(before);assertThat(attachments.findByAssetId(asset.getId())).isEmpty();
    }
    @Test void duplicateCoverReusesVerifiedBytesAndCurrentPrimaryWithoutAnotherReceipt() throws Exception {
        UUID first=upload("COVER"),second=upload("COVER","different.png",alternatePng());
        mvc.perform(post("/api/attachments/{id}/set-primary",second)).andExpect(status().isOk());
        long receipts=trash.count();String path=attachments.findById(first).orElseThrow().getRelativePath();
        assertThat(upload("COVER","再次上传.png",PNG)).isEqualTo(first);
        assertThat(attachments.findByAssetId(asset.getId())).hasSize(2);
        assertThat(workMetadata.findById(asset.getId()).orElseThrow().getCoverAttachmentId()).isEqualTo(second);
        assertThat(trash.count()).isEqualTo(receipts);assertThat(Files.readAllBytes(Path.of(path))).isEqualTo(PNG);
        var elsewhere=nodes.saveAndFlush(StorageNode.builder().name("新资源位置").providerType("LOCAL").connectionConfig("{}").build());
        Path next=Files.createDirectories(ROOT.resolve("duplicate-next-"+asset.getId()));
        mvc.perform(put("/api/settings/resource-location").contentType("application/json").content(new com.fasterxml.jackson.databind.ObjectMapper().writeValueAsString(
                Map.of("useDefault",false,"storageNodeId",elsewhere.getId(),"path",next.toString())))).andExpect(status().isOk());
        assertThat(upload("COVER")).isEqualTo(first);try(var children=Files.list(next)){assertThat(children.count()).isZero();}
    }
    @Test void missingOrCorruptedCoverIsNeverReusedFromDatabaseFingerprintAlone() throws Exception {
        UUID first=upload("COVER");Files.writeString(Path.of(attachments.findById(first).orElseThrow().getRelativePath()),"corrupted");
        UUID second=upload("COVER");assertThat(second).isNotEqualTo(first);
        Files.delete(Path.of(attachments.findById(second).orElseThrow().getRelativePath()));
        UUID third=upload("COVER");assertThat(third).isNotIn(first,second);
        assertThat(Files.readAllBytes(Path.of(attachments.findById(third).orElseThrow().getRelativePath()))).isEqualTo(PNG);
    }
    @Test void textPreviewPreservesDisplayNameAndNeverParsesXmlOrMarkup() throws Exception {
        String literal="<?xml version=\"1.0\"?><!DOCTYPE book [<!ENTITY secret SYSTEM \"file:///etc/passwd\">]><book>&secret;<script>alert(1)</script>中文</book>";
        UUID id=upload("NFO_META","../文档/我的作品.nfo",literal.getBytes(java.nio.charset.StandardCharsets.UTF_8));
        var row=attachments.findById(id).orElseThrow();assertThat(row.getFileName()).isEqualTo("我的作品.nfo");
        assertThat(row.getRelativePath()).doesNotContain("我的作品");
        mvc.perform(get("/api/attachments/{id}/preview",id)).andExpect(status().isOk())
                .andExpect(jsonPath("$.fileName").value("我的作品.nfo")).andExpect(jsonPath("$.content").value(literal));
        assertThat(Files.readAllBytes(Path.of(row.getRelativePath()))).isEqualTo(literal.getBytes(java.nio.charset.StandardCharsets.UTF_8));
        mvc.perform(get("/api/attachments/{id}/preview",upload("COVER"))).andExpect(status().isUnsupportedMediaType());
        mvc.perform(get("/api/attachments/{id}/preview",UUID.randomUUID())).andExpect(status().isNotFound());
    }
    @Test void previewReadsChineseEncodingsAndRejectsChangedMissingBinaryAndOversizedFiles() throws Exception {
        String text="作品简介：中文内容\n作者：测试";
        for(String encoding:List.of("UTF-8","UTF-16","GB18030")) {
            UUID id=upload("NFO_META",encoding+".nfo",text.getBytes(java.nio.charset.Charset.forName(encoding)));
            mvc.perform(get("/api/attachments/{id}/preview",id)).andExpect(status().isOk()).andExpect(jsonPath("$.content").value(text));
        }
        UUID id=upload("NFO_META","original.nfo",text.getBytes(java.nio.charset.StandardCharsets.UTF_8));
        Path path=Path.of(attachments.findById(id).orElseThrow().getRelativePath());Files.writeString(path,"changed");
        mvc.perform(get("/api/attachments/{id}/preview",id)).andExpect(status().isConflict());Files.delete(path);
        mvc.perform(get("/api/attachments/{id}/preview",id)).andExpect(status().isNotFound());
        UUID binary=upload("NFO_META","binary.nfo",new byte[]{0,1,2,3});
        mvc.perform(get("/api/attachments/{id}/preview",binary)).andExpect(status().isUnsupportedMediaType());
        var row=attachments.findById(binary).orElseThrow();row.setFileSize((long)AttachmentTextPreview.MAX_BYTES+1);attachments.saveAndFlush(row);
        mvc.perform(get("/api/attachments/{id}/preview",binary)).andExpect(status().isPayloadTooLarge());
        mvc.perform(multipart("/api/attachments/upload").file(new MockMultipartFile("file","fake.png","image/png","not an image".getBytes()))
                .param("assetId",asset.getId().toString()).param("role","COVER")).andExpect(status().isBadRequest());
    }

}
