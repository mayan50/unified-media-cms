package com.unifiedmedia.cms.security;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import com.unifiedmedia.cms.controller.SettingsController;
import com.unifiedmedia.cms.dto.StorageNodeResponse;
import com.unifiedmedia.cms.entity.AppSetting;
import com.unifiedmedia.cms.entity.StorageNode;
import com.unifiedmedia.cms.repository.AppSettingRepository;
import com.unifiedmedia.cms.repository.StorageNodeRepository;
import com.unifiedmedia.cms.security.resolve.SecretFieldUpdate;
import com.unifiedmedia.cms.security.resolve.SecretUpdateAction;
import com.unifiedmedia.cms.security.store.ManagedSecret;
import com.unifiedmedia.cms.security.store.ManagedSecretRepository;
import com.unifiedmedia.cms.security.store.ManagedSecretStore;
import com.unifiedmedia.cms.security.store.ManagedSecretStoreException;
import com.unifiedmedia.cms.security.validation.CredentialPersistenceStartupValidator;
import com.unifiedmedia.cms.service.SettingsService;
import com.unifiedmedia.cms.service.StorageService;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.http.ResponseEntity;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.web.server.ResponseStatusException;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.Statement;
import java.util.Arrays;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * SEC-02 真实 PostgreSQL 集成证明：业务配置只保存 secretRef，KEEP/REPLACE/CLEAR
 * 与 Storage credential DTO/启动审计在真实 JPA/Flyway/ManagedSecret 上闭环。
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.NONE)
@org.springframework.test.annotation.DirtiesContext(classMode=org.springframework.test.annotation.DirtiesContext.ClassMode.AFTER_CLASS)
@org.springframework.test.context.TestExecutionListeners(
        listeners=CredentialProtectionIntegrationTest.DatabaseCleanupListener.class,
        mergeMode=org.springframework.test.context.TestExecutionListeners.MergeMode.MERGE_WITH_DEFAULTS)
class CredentialProtectionIntegrationTest {

    private static final String ADMIN_URL =
            envOr("IT_ADMIN_URL", "jdbc:postgresql://localhost:5432/postgres");
    private static final String ADMIN_USER =
            envOr("IT_ADMIN_USERNAME", System.getProperty("user.name"));
    private static final String ADMIN_PASSWORD = envOr("IT_ADMIN_PASSWORD", "");
    private static final String DB_NAME =
            "sec02_it_" + UUID.randomUUID().toString().replace("-", "").substring(0, 10);
    private static final String TEST_MASTER_KEY_B64 = Base64.getEncoder().encodeToString(new byte[]{
            32, 31, 30, 29, 28, 27, 26, 25, 24, 23, 22, 21, 20, 19, 18, 17,
            16, 15, 14, 13, 12, 11, 10, 9, 8, 7, 6, 5, 4, 3, 2, 1});

    private static final java.nio.file.Path PLUGINS;
    static {
        try {
            PLUGINS=com.unifiedmedia.cms.plugin.PluginTestCatalog.stageBuiltPlugins(
                    Files.createTempDirectory("cms-credential-plugins-").resolve("plugins"));
        } catch (java.io.IOException e) { throw new IllegalStateException("无法准备隔离插件目录",e); }
        createDatabase(DB_NAME);
        Runtime.getRuntime().addShutdownHook(new Thread(() -> dropDatabase(DB_NAME)));
    }

    @DynamicPropertySource
    static void datasource(DynamicPropertyRegistry registry) {
        registry.add("cms.plugin.dir", () -> PLUGINS.toString());
        registry.add("spring.datasource.url", () -> databaseUrl(DB_NAME));
        registry.add("spring.datasource.username", () -> ADMIN_USER);
        registry.add("spring.datasource.password", () -> ADMIN_PASSWORD);
        registry.add("cms.security.secrets.master-key", () -> TEST_MASTER_KEY_B64);
    }

    @Autowired SettingsService settingsService;
    @Autowired SettingsController settingsController;
    @Autowired com.unifiedmedia.cms.ai.AiCatalogService aiCatalog;
    @Autowired StorageService storageService;
    @Autowired AppSettingRepository appSettingRepository;
    @Autowired StorageNodeRepository storageNodeRepository;
    @Autowired ManagedSecretRepository managedSecretRepository;
    @Autowired ManagedSecretStore managedSecretStore;
    @Autowired CredentialPersistenceStartupValidator persistenceValidator;
    @Autowired ObjectMapper objectMapper;
    @Autowired JdbcTemplate jdbcTemplate;
    @Autowired com.unifiedmedia.cms.plugin.NodeDefaultSettingsService nodeDefaults;
    @Autowired org.springframework.transaction.PlatformTransactionManager transactionManager;
    @Autowired com.unifiedmedia.cms.product.ProductService products;
    @Autowired com.unifiedmedia.cms.repository.PipelineRunRepository runs;
    @Autowired com.unifiedmedia.cms.service.ProcessingRecordsService processingRecords;
    @Autowired com.unifiedmedia.cms.service.PipelineJobService jobs;
    @Autowired com.unifiedmedia.cms.repository.PipelineTaskRepository recordTasks;

    @Test void processingRecordsSeparateRunsAndDoNotUseTheJobsCurrentStatus() throws Exception {
        var directory=Files.createTempDirectory("records-query-it-");var file=directory.resolve("输入.txt");
        Files.writeString(file,"仅创建运行和查询记录，不派发正文处理。");
        try {
            var source=storageNodeRepository.saveAndFlush(StorageNode.builder().name("records-query-input").providerType("LOCAL").connectionConfig("{}").build());
            var submitted=products.submit("novel-organizer",new com.unifiedmedia.cms.product.ProductJobRequest("处理记录隔离验证",
                    new com.unifiedmedia.cms.product.ProductJobRequest.StoragePath(source.getId(),directory.toString()),
                    Map.of("analysis.ai",false,"metadata.jjwxc",false,"metadata.douban",false)));
            var first=runs.findById(submitted.runId()).orElseThrow();first.setStatus(com.unifiedmedia.cms.entity.PipelineRunStatus.PENDING_ARBITRATION);runs.saveAndFlush(first);
            var second=jobs.startRun(submitted.jobId());second.setStatus(com.unifiedmedia.cms.entity.PipelineRunStatus.SUCCESS);runs.saveAndFlush(second);
            recordTasks.saveAndFlush(com.unifiedmedia.cms.entity.PipelineTask.builder().jobId(submitted.jobId()).runId(first.getId()).filePath(file.toString()).status("PENDING_ARBITRATION").build());
            recordTasks.saveAndFlush(com.unifiedmedia.cms.entity.PipelineTask.builder().jobId(submitted.jobId()).runId(second.getId()).filePath(file.toString()).status("SUCCESS").build());
            var all=processingRecords.list(null,"处理记录隔离验证",1,20);
            assertThat(all.get("total")).isEqualTo(2L);
            @SuppressWarnings("unchecked") var rows=(java.util.List<com.unifiedmedia.cms.service.ProcessingRecordsService.Record>)all.get("items");
            assertThat(rows).anySatisfy(row->{assertThat(row.id()).isEqualTo(first.getId());assertThat(row.status()).isEqualTo("PENDING_ARBITRATION");assertThat(row.counts()).containsExactlyEntriesOf(Map.of("PENDING_ARBITRATION",1L));});
            assertThat(rows).anySatisfy(row->{assertThat(row.id()).isEqualTo(second.getId());assertThat(row.status()).isEqualTo("SUCCESS");assertThat(row.counts()).containsExactlyEntriesOf(Map.of("SUCCESS",1L));});
            assertThat(processingRecords.list("ATTENTION","处理记录隔离验证",1,20).get("total")).isEqualTo(1L);
            assertThat(processingRecords.list("ACTIVE","处理记录隔离验证",1,20).get("total")).isEqualTo(0L);
            assertThatThrownBy(()->processingRecords.list("not-a-status","",1,20)).isInstanceOf(IllegalArgumentException.class);
        } finally {Files.deleteIfExists(file);Files.deleteIfExists(directory);}
    }

    @BeforeEach
    void cleanScenarioRows() {
        for(String key:com.unifiedmedia.cms.plugin.NodeDefaultSettingsService.COOKIE_SETTING_KEYS) {
            appSettingRepository.findBySettingKey(key).ifPresent(appSettingRepository::delete);
            appSettingRepository.findBySettingKey(key.substring(0,key.length()-8)).ifPresent(appSettingRepository::delete);
        }
        jdbcTemplate.update("DELETE FROM ai_model_bindings");
        jdbcTemplate.update("DELETE FROM ai_service_connections");
        storageNodeRepository.findAll().stream()
                .filter(n -> n.getName() != null && n.getName().startsWith("sec02-"))
                .forEach(storageNodeRepository::delete);
        appSettingRepository.flush();
        storageNodeRepository.flush();
    }

    public static class DatabaseCleanupListener extends org.springframework.test.context.support.AbstractTestExecutionListener {
        @Override public int getOrder() {return 2500;}
        @Override public void afterTestClass(org.springframework.test.context.TestContext context) {cleanup();}
    }

    static void cleanup() {
        dropDatabase(DB_NAME);
    }

    @Test
    void storageCredentialsPersistAsRefsAndPublicDtoContainsOnlyState() {
        StorageNode webdav = storageService.createNode(
                "sec02-webdav", "WEBDAV",
                Map.of("url", "https://dav.example.invalid/root", "username", "example-user"),
                Map.of("password", new SecretFieldUpdate(
                        SecretUpdateAction.REPLACE, "fixture-webdav-password")),
                true, false);

        Map<String, Object> webdavConfig = webdav.getConfig();
        UUID webdavSecretId = managedId(webdavConfig.get("password"));
        assertThat(webdavConfig.toString()).doesNotContain("fixture-webdav-password");
        StorageNodeResponse webdavResponse = storageService.getNodeResponse(webdav.getId());
        assertThat(webdavResponse.getConnectionConfig())
                .containsEntry("url", "https://dav.example.invalid/root")
                .containsEntry("username", "example-user")
                .doesNotContainKey("password");
        assertThat(webdavResponse.getCredentialStates()).containsEntry("password", true);
        assertThat(webdavResponse.toString()).doesNotContain("$secretRef");

        StorageNode updated = storageService.updateNode(
                webdav.getId(), "sec02-webdav", "WEBDAV",
                Map.of("url", "https://dav.example.invalid/changed", "username", "example-user"),
                Map.of("password", SecretFieldUpdate.keep()),
                true, webdav.getAutoSwitchThreshold());
        assertThat(managedId(updated.getConfig().get("password"))).isEqualTo(webdavSecretId);

        StorageNode s3 = storageService.createNode(
                "sec02-s3", "S3",
                Map.of("endpoint", "https://s3.example.invalid", "region", "us-east-1",
                        "bucket", "example-bucket"),
                Map.of(
                        "accessKey", new SecretFieldUpdate(
                                SecretUpdateAction.REPLACE, "example-access-key"),
                        "secretKey", new SecretFieldUpdate(
                                SecretUpdateAction.REPLACE, "example-secret-key")),
                false, false);
        Map<String, Object> s3Config = s3.getConfig();
        assertThat(s3Config.get("accessKey")).isInstanceOf(Map.class);
        assertThat(s3Config.get("secretKey")).isInstanceOf(Map.class);
        assertThat(s3Config.toString())
                .doesNotContain("example-access-key")
                .doesNotContain("example-secret-key");
        StorageNodeResponse s3Response = storageService.getNodeResponse(s3.getId());
        assertThat(s3Response.getConnectionConfig())
                .containsKeys("endpoint", "region", "bucket")
                .doesNotContainKeys("accessKey", "secretKey");
        assertThat(s3Response.getCredentialStates())
                .containsEntry("accessKey", true)
                .containsEntry("secretKey", true);
    }

    @Test
    void startupAuditFailsClosedForPlaintextAndMalformedReferencesWithoutEchoingValue() {
        assertThat(persistenceValidator.auditAll().clean()).isTrue();

        String marker = "fixture-startup-audit-secret";
        insertRawLlmConfig("""
                {"provider":"openai","baseUrl":"https://example.invalid","modelName":"m",
                 "apiKey":"fixture-startup-audit-secret"}
                """);
        assertThatThrownBy(() -> persistenceValidator.run(null))
                .isInstanceOf(ManagedSecretStoreException.class)
                .hasMessageNotContaining(marker)
                .hasMessageContaining("凭据持久化启动审计失败");

        jdbcTemplate.update("DELETE FROM ai_service_connections");
        insertRawLlmConfig("""
                {"provider":"openai","baseUrl":"https://example.invalid","modelName":"m",
                 "apiKey":{"$secretRef":"managed:not-a-uuid","extra":"x"}}
                """);
        assertThatThrownBy(() -> persistenceValidator.run(null))
                .isInstanceOf(ManagedSecretStoreException.class)
                .hasMessageNotContaining("not-a-uuid")
                .hasMessageContaining("凭据持久化启动审计失败");
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(strings={"DoubanScraperNode","JjwxcScraperNode"})
    void sourceCookieIsEncryptedAtomicAndOldSnapshotReferenceRemainsImmutable(String type) throws Exception {
        String plugin="DoubanScraperNode".equals(type)?"douban-scraper":"jjwxc-scraper",key="plugin.node."+type+".secrets";
        var first=nodeDefaults.saveConfiguration(plugin,type,Map.of("sourcePriority",12),
                new SecretFieldUpdate(SecretUpdateAction.REPLACE,"session=fixture-cookie-v1"));
        assertThat(first.cookie().configured()).isTrue();
        var snapshot=nodeDefaults.effective(type,Map.of());
        UUID firstId=managedId(snapshot.get("cookie"));
        String publicJson=objectMapper.writeValueAsString(first);
        assertThat(publicJson).doesNotContain("session=","$secretRef",firstId.toString());
        assertThat(appSettingRepository.findBySettingKey(key).orElseThrow().getSettingValue()).doesNotContain("fixture-cookie");
        nodeDefaults.saveConfiguration(plugin,type,Map.of("sourcePriority",23),SecretFieldUpdate.keep());
        assertThat(managedId(nodeDefaults.effective(type,Map.of()).get("cookie"))).isEqualTo(firstId);
        nodeDefaults.saveConfiguration(plugin,type,Map.of(),new SecretFieldUpdate(SecretUpdateAction.REPLACE,"session=fixture-cookie-v2"));
        UUID nextId=managedId(nodeDefaults.effective(type,Map.of()).get("cookie"));
        assertThat(nextId).isNotEqualTo(firstId);
        byte[] previous=managedSecretStore.resolve(firstId),next=managedSecretStore.resolve(nextId);
        try {
            assertThat(new String(previous,StandardCharsets.UTF_8)).isEqualTo("session=fixture-cookie-v1");
            assertThat(new String(next,StandardCharsets.UTF_8)).isEqualTo("session=fixture-cookie-v2");
        } finally { Arrays.fill(previous,(byte)0);Arrays.fill(next,(byte)0); }
        assertThat(managedId(snapshot.get("cookie"))).isEqualTo(firstId);
        assertThat(nodeDefaults.effective(type,Map.of("cookie",snapshot.get("cookie"))).get("cookie")).isEqualTo(snapshot.get("cookie"));
        long count=managedSecretRepository.count();
        assertThatThrownBy(()->nodeDefaults.saveConfiguration(plugin,type,Map.of("unknown",1),
                new SecretFieldUpdate(SecretUpdateAction.REPLACE,"session=must-not-save"))).isInstanceOf(IllegalArgumentException.class);
        assertThat(managedSecretRepository.count()).isEqualTo(count);
        assertThatThrownBy(()->new org.springframework.transaction.support.TransactionTemplate(transactionManager).execute(status->{
            nodeDefaults.saveConfiguration(plugin,type,Map.of("sourcePriority",99),
                    new SecretFieldUpdate(SecretUpdateAction.REPLACE,"session=rollback-fixture"));
            throw new IllegalStateException("controlled-rollback");
        })).isInstanceOf(IllegalStateException.class);
        assertThat(managedSecretRepository.count()).isEqualTo(count);
        assertThat(managedId(nodeDefaults.effective(type,Map.of()).get("cookie"))).isEqualTo(nextId);
        assertThat(nodeDefaults.view(plugin,type).values().get("sourcePriority")).isEqualTo(0);
        nodeDefaults.saveConfiguration(plugin,type,Map.of(),new SecretFieldUpdate(SecretUpdateAction.CLEAR,null));
        assertThat(nodeDefaults.view(plugin,type).cookie().configured()).isFalse();
        assertThat(nodeDefaults.effective(type,Map.of())).doesNotContainKey("cookie");
        assertThat(managedSecretRepository.existsById(firstId)).isTrue();
        assertThat(managedSecretRepository.existsById(nextId)).isTrue();
        assertThat(persistenceValidator.auditAll().clean()).isTrue();
    }

    @Test void sourceCookieAuditAndGenericSettingsRoutesFailClosedWithoutEcho() throws Exception {
        String key="plugin.node.DoubanScraperNode.secrets";
        settingsService.saveSetting(key,Map.of("cookie","session=fixture-plaintext"));
        var report=persistenceValidator.auditAll();
        assertThat(report.clean()).isFalse();assertThat(report.plaintext()).isEqualTo(1);
        assertThat(report.toString()).doesNotContain("fixture-plaintext",key);
        assertThat(nodeDefaults.view("douban-scraper","DoubanScraperNode").cookie().error()).isTrue();
        assertThatThrownBy(()->nodeDefaults.effective("DoubanScraperNode",Map.of()))
                .isInstanceOf(IllegalArgumentException.class).hasMessage("插件凭据引用无效");
        assertThatThrownBy(()->settingsController.getSetting(key)).isInstanceOf(ResponseStatusException.class);
        assertThatThrownBy(()->settingsController.saveSetting(key,Map.of("cookie","fixture"))).isInstanceOf(ResponseStatusException.class);
        // Explicit CLEAR repairs malformed legacy configuration, without guessing or returning it.
        nodeDefaults.saveConfiguration("douban-scraper","DoubanScraperNode",Map.of(),new SecretFieldUpdate(SecretUpdateAction.CLEAR,null));
        assertThat(persistenceValidator.auditAll().clean()).isTrue();
        var missing=Map.of("cookie",Map.of("$secretRef","managed:"+UUID.randomUUID()));
        assertThatThrownBy(()->settingsService.saveSetting(key,missing)).isInstanceOf(org.springframework.dao.DataIntegrityViolationException.class);
        // This audit still needs to prove pre-guard legacy/corrupt data is refused. Inject only in this random fixture DB.
        jdbcTemplate.execute("ALTER TABLE app_settings DISABLE TRIGGER pin_managed_secret_references");
        try {settingsService.saveSetting(key,missing);}
        finally {jdbcTemplate.execute("ALTER TABLE app_settings ENABLE TRIGGER pin_managed_secret_references");}
        assertThat(persistenceValidator.auditAll().missingManaged()).isEqualTo(1);
        assertThat(nodeDefaults.view("douban-scraper","DoubanScraperNode").cookie().error()).isTrue();
    }

    @Test void sourceCookieIsFrozenInRealRunWithoutSendingAnySourceRequest() throws Exception {
        var directory=java.nio.file.Files.createTempDirectory("cookie-snapshot-it-");
        var file=directory.resolve("快照证明.txt");
        java.nio.file.Files.writeString(file,"第一章\n只创建Run，不派发来源请求。");
        try {
            var source=storageNodeRepository.saveAndFlush(StorageNode.builder().name("sec02-cookie-source")
                    .providerType("LOCAL").connectionConfig("{}").build());
            nodeDefaults.saveConfiguration("douban-scraper","DoubanScraperNode",Map.of(),
                    new SecretFieldUpdate(SecretUpdateAction.REPLACE,"session=frozen-cookie-fixture"));
            UUID frozenId=managedId(nodeDefaults.effective("DoubanScraperNode",Map.of()).get("cookie"));
            var submitted=products.submit("novel-organizer",new com.unifiedmedia.cms.product.ProductJobRequest("Cookie冻结",
                    new com.unifiedmedia.cms.product.ProductJobRequest.StoragePath(source.getId(),directory.toString()),
                    Map.of("analysis.ai",false,"metadata.jjwxc",false,"metadata.douban",true)));
            var original=runs.findById(submitted.runId()).orElseThrow();
            assertThat(original.getGraphDefinitionSnapshot()).isNull();
            assertThat(original.getCompiledPlanSnapshot()).isNull();
            String plan=objectMapper.writeValueAsString(original.getBookPlan());
            assertThat(plan).contains("managed:"+frozenId).doesNotContain("frozen-cookie-fixture");
            nodeDefaults.saveConfiguration("douban-scraper","DoubanScraperNode",Map.of(),
                    new SecretFieldUpdate(SecretUpdateAction.REPLACE,"session=next-cookie-fixture"));
            assertThat(managedId(nodeDefaults.effective("DoubanScraperNode",Map.of()).get("cookie"))).isNotEqualTo(frozenId);
            var persisted=runs.findById(submitted.runId()).orElseThrow();
            assertThat(objectMapper.writeValueAsString(persisted.getBookPlan())).isEqualTo(plan);
        } finally { java.nio.file.Files.deleteIfExists(file);java.nio.file.Files.deleteIfExists(directory); }
    }

    private UUID managedId(Object value) {
        assertThat(value).isInstanceOf(Map.class);
        Object raw = ((Map<?, ?>) value).get("$secretRef");
        assertThat(raw).isInstanceOf(String.class);
        String ref = (String) raw;
        assertThat(ref).startsWith("managed:");
        return UUID.fromString(ref.substring("managed:".length()));
    }

    private com.unifiedmedia.cms.ai.AiCatalogService.Draft aiDraft(UUID id,Integer revision,String base,String key,String receipt,java.util.List<com.unifiedmedia.cms.ai.AiCatalogService.ModelInput> models){
        return new com.unifiedmedia.cms.ai.AiCatalogService.Draft(id,revision,"测试服务","openai",base,
                key==null?SecretFieldUpdate.keep():new SecretFieldUpdate(SecretUpdateAction.REPLACE,key),models,receipt,models.isEmpty()?null:models.get(0).modelKey());
    }
    private java.util.List<com.unifiedmedia.cms.ai.AiCatalogService.ModelInput> aiModels(){return java.util.List.of(
            new com.unifiedmedia.cms.ai.AiCatalogService.ModelInput("fixture-model","本地测试模型",null,null,java.util.List.of(),"auto",30));}

    @Test void aiCatalogDraftCheckSaveReplaceAndPublicViewsProtectCredentials() throws Exception {
        var authorization=new AtomicReference<String>();var query=new AtomicReference<String>();var calls=new AtomicInteger();
        var server=HttpServer.create(new InetSocketAddress("127.0.0.1",0),0);
        server.createContext("/v1/models",exchange->{calls.incrementAndGet();authorization.set(exchange.getRequestHeaders().getFirst("Authorization"));query.set(exchange.getRequestURI().getRawQuery());writeJson(exchange,200,"{\"data\":[{\"id\":\"fixture-model\"},{\"id\":\"second\"}]}");});server.start();
        try{
            String base="http://127.0.0.1:"+server.getAddress().getPort();
            assertThatThrownBy(()->aiCatalog.save(aiDraft(null,null,base,"fixture-key-v1",null,aiModels()))).isInstanceOf(ResponseStatusException.class);
            assertThat(calls).hasValue(0);
            var checked=aiCatalog.probe(new com.unifiedmedia.cms.ai.AiCatalogService.Probe(aiDraft(null,null,base,"fixture-key-v1",null,aiModels()),null,false,false));
            assertThat(checked.models()).containsExactly("fixture-model","second");assertThat(authorization.get()).isEqualTo("Bearer fixture-key-v1");assertThat(query.get()).isNull();
            assertThatThrownBy(()->aiCatalog.save(aiDraft(null,null,base,"fixture-key-other",checked.verificationToken(),aiModels()))).isInstanceOf(ResponseStatusException.class);
            var first=aiCatalog.save(aiDraft(null,null,base,"fixture-key-v1",checked.verificationToken(),aiModels()));
            var original=jdbcTemplate.queryForObject("SELECT api_key::text FROM ai_service_connections WHERE id=?",String.class,first.id());
            assertThat(original).doesNotContain("fixture-key-v1");UUID originalId=managedId(objectMapper.readValue(original,Map.class));
            var kept=aiCatalog.save(aiDraft(first.id(),first.revision(),base,null,null,aiModels()));
            assertThat(kept.models().get(0).id()).isEqualTo(first.models().get(0).id());
            assertThatThrownBy(()->aiCatalog.probe(new com.unifiedmedia.cms.ai.AiCatalogService.Probe(aiDraft(first.id(),kept.revision(),"http://127.0.0.1:1",null,null,aiModels()),null,false,false))).isInstanceOf(ResponseStatusException.class).hasMessageContaining("重新填写Key");
            var nextDraft=aiDraft(first.id(),kept.revision(),base,"fixture-key-v2",null,aiModels());
            var nextCheck=aiCatalog.probe(new com.unifiedmedia.cms.ai.AiCatalogService.Probe(nextDraft,null,false,false));
            aiCatalog.save(aiDraft(first.id(),kept.revision(),base,"fixture-key-v2",nextCheck.verificationToken(),aiModels()));
            String next=jdbcTemplate.queryForObject("SELECT api_key::text FROM ai_service_connections WHERE id=?",String.class,first.id());
            assertThat(managedId(objectMapper.readValue(next,Map.class))).isNotEqualTo(originalId);
            byte[] previous=managedSecretStore.resolve(originalId);try{assertThat(new String(previous,StandardCharsets.UTF_8)).isEqualTo("fixture-key-v1");}finally{Arrays.fill(previous,(byte)0);}
            assertThat(objectMapper.writeValueAsString(aiCatalog.catalog())).doesNotContain("fixture-key","$secretRef",originalId.toString());
            assertThat(persistenceValidator.auditAll().clean()).isTrue();assertThat(calls).hasValue(2);
        }finally{server.stop(0);}
    }

    @Test void aiCatalogBindingsBlockDeletingReferencedModelsAndRollbackInvalidEdits() throws Exception {
        var server=HttpServer.create(new InetSocketAddress("127.0.0.1",0),0);server.createContext("/v1/models",e->writeJson(e,200,"{\"data\":[]}"));server.start();
        try{
            String base="http://127.0.0.1:"+server.getAddress().getPort();
            var check=aiCatalog.probe(new com.unifiedmedia.cms.ai.AiCatalogService.Probe(aiDraft(null,null,base,null,null,aiModels()),null,false,false));
            var saved=aiCatalog.save(aiDraft(null,null,base,null,check.verificationToken(),aiModels()));UUID model=saved.models().get(0).id();
            aiCatalog.bindings(Map.of("default",model,"web_metadata",model));
            assertThatThrownBy(()->aiCatalog.delete(saved.id())).isInstanceOf(ResponseStatusException.class);
            assertThatThrownBy(()->aiCatalog.save(aiDraft(saved.id(),saved.revision(),base,null,null,java.util.List.of()))).isInstanceOf(ResponseStatusException.class);
            assertThat(aiCatalog.catalog().services().get(0).revision()).isEqualTo(saved.revision());
            assertThatThrownBy(()->aiCatalog.bindings(Map.of("unknown",model))).isInstanceOf(ResponseStatusException.class);
            assertThat(aiCatalog.catalog().bindings()).containsEntry("default",model);
            aiCatalog.bindings(Map.of());aiCatalog.delete(saved.id());assertThat(aiCatalog.catalog().services()).isEmpty();
        }finally{server.stop(0);}
    }

    @Test void aiCatalogManualModelCanVerifyUnsupportedCatalogWithoutSavingOrAutomaticInference() throws Exception {
        var calls=new AtomicInteger();var auth=new AtomicReference<String>();
        var server=HttpServer.create(new InetSocketAddress("127.0.0.1",0),0);
        server.createContext("/v1/models",e->writeJson(e,404,"{\"error\":\"fixture-upstream-secret\"}"));
        server.createContext("/v1/chat/completions",e->{calls.incrementAndGet();auth.set(e.getRequestHeaders().getFirst("Authorization"));assertThat(e.getRequestURI().getRawQuery()).isNull();writeJson(e,200,"{\"choices\":[{\"message\":{\"content\":\"OK\"}}]}");});server.start();
        try{
            String base="http://127.0.0.1:"+server.getAddress().getPort();var draft=aiDraft(null,null,base,"fixture-draft-key",null,aiModels());
            assertThatThrownBy(()->aiCatalog.probe(new com.unifiedmedia.cms.ai.AiCatalogService.Probe(draft,null,false,false))).isInstanceOf(ResponseStatusException.class).hasMessageNotContaining("fixture-upstream-secret");
            assertThatThrownBy(()->aiCatalog.probe(new com.unifiedmedia.cms.ai.AiCatalogService.Probe(draft,"fixture-model",true,false))).isInstanceOf(ResponseStatusException.class);assertThat(calls).hasValue(0);
            var tested=aiCatalog.probe(new com.unifiedmedia.cms.ai.AiCatalogService.Probe(draft,"fixture-model",true,true));
            assertThat(tested.answer()).isEqualTo("OK");assertThat(auth.get()).isEqualTo("Bearer fixture-draft-key");assertThat(aiCatalog.catalog().services()).isEmpty();
            aiCatalog.save(aiDraft(null,null,base,"fixture-draft-key",tested.verificationToken(),aiModels()));assertThat(calls).hasValue(1);
        }finally{server.stop(0);}
    }

    @Test void oldAiSettingsCannotBeRecreatedThroughGenericEndpoints(){
        assertThatThrownBy(()->settingsController.saveSetting("llm",Map.of())).isInstanceOf(ResponseStatusException.class);
        assertThatThrownBy(()->settingsController.getSetting("llm_config")).isInstanceOf(ResponseStatusException.class);
        assertThatThrownBy(()->settingsService.saveSetting("llm_config",Map.of())).isInstanceOf(IllegalArgumentException.class);
    }

    @Test void aiModelSpecificationsRoundTripAndRejectInvalidLimits() throws Exception {
        var server=HttpServer.create(new InetSocketAddress("127.0.0.1",0),0);
        var body=new AtomicReference<String>();
        server.createContext("/v1/models",e->writeJson(e,200,"{\"data\":[{\"id\":\"fixture-model\",\"context_length\":32768,\"top_provider\":{\"max_completion_tokens\":8192}},{\"id\":\"unknown\"},{\"id\":\"bad\",\"context_length\":-1,\"max_output_tokens\":\"guess\"}]}"));
        server.createContext("/v1/chat/completions",e->{body.set(new String(e.getRequestBody().readAllBytes(),StandardCharsets.UTF_8));writeJson(e,200,"{\"choices\":[{\"message\":{\"content\":\"OK\"}}]}");});server.start();
        try{
            String base="http://127.0.0.1:"+server.getAddress().getPort()+"/v1";
            var model=new com.unifiedmedia.cms.ai.AiCatalogService.ModelInput("fixture-model","",32768,8192,java.util.List.of("thinking","structured_output"),"low",30);
            var check=aiCatalog.probe(new com.unifiedmedia.cms.ai.AiCatalogService.Probe(aiDraft(null,null,base,null,null,java.util.List.of(model)),null,false,false));
            assertThat(check.modelDetails().get("fixture-model").contextWindow()).isEqualTo(32768);
            assertThat(check.modelDetails().get("fixture-model").maxOutputTokens()).isEqualTo(8192);
            assertThat(check.modelDetails()).doesNotContainKeys("unknown","bad");
            var saved=aiCatalog.save(aiDraft(null,null,base,null,check.verificationToken(),java.util.List.of(model)));
            var read=saved.models().get(0);assertThat(read.name()).isEqualTo("fixture-model");assertThat(read.contextWindow()).isEqualTo(32768);assertThat(read.maxOutputTokens()).isEqualTo(8192);assertThat(read.capabilities()).containsExactly("thinking","structured_output");assertThat(read.reasoningEffort()).isEqualTo("low");
            aiCatalog.probe(new com.unifiedmedia.cms.ai.AiCatalogService.Probe(aiDraft(saved.id(),saved.revision(),base,null,null,java.util.List.of(model)),"fixture-model",true,true));
            assertThat(objectMapper.readTree(body.get()).path("reasoning_effort").asText()).isEqualTo("low");
            assertThat(objectMapper.readTree(body.get()).path("max_tokens").asInt()).isEqualTo(8192);
            assertThat(body.get()).doesNotContain("context_window","num_ctx","think\"");
            for(var invalid:java.util.List.of(
                    new com.unifiedmedia.cms.ai.AiCatalogService.ModelInput("fixture-model","",100,101,java.util.List.of(),"auto",30),
                    new com.unifiedmedia.cms.ai.AiCatalogService.ModelInput("fixture-model","",0,null,java.util.List.of(),"auto",30),
                    new com.unifiedmedia.cms.ai.AiCatalogService.ModelInput("fixture-model","",null,null,java.util.List.of("unknown"),"auto",30),
                    new com.unifiedmedia.cms.ai.AiCatalogService.ModelInput("fixture-model","",null,null,java.util.List.of(),"high",30))) {
                assertThatThrownBy(()->aiCatalog.save(aiDraft(saved.id(),saved.revision(),base,null,null,java.util.List.of(invalid)))).isInstanceOf(ResponseStatusException.class);
            }
            assertThat(aiCatalog.catalog().services().get(0).models().get(0).contextWindow()).isEqualTo(32768);
            var cleared=aiCatalog.save(aiDraft(saved.id(),saved.revision(),base,null,null,aiModels()));assertThat(cleared.models().get(0).contextWindow()).isNull();assertThat(cleared.models().get(0).maxOutputTokens()).isNull();
            var nativeDraft=new com.unifiedmedia.cms.ai.AiCatalogService.Draft(null,null,"不支持的协议","ollama",base,SecretFieldUpdate.keep(),aiModels(),null,null);
            assertThatThrownBy(()->aiCatalog.probe(new com.unifiedmedia.cms.ai.AiCatalogService.Probe(nativeDraft,null,false,false))).isInstanceOf(ResponseStatusException.class).hasMessageContaining("OpenAI兼容");
        }finally{server.stop(0);}
    }

    @Test void aiSpecsMigrationPreservesConnectionModelBindingAndCredentialReference() throws Exception {
        String schema="ai_specs_"+UUID.randomUUID().toString().replace("-","");
        try(var connection=DriverManager.getConnection(databaseUrl(DB_NAME),ADMIN_USER,ADMIN_PASSWORD);var statement=connection.createStatement()){
            statement.execute("CREATE SCHEMA "+schema);connection.setSchema(schema);
            try{
                org.springframework.jdbc.datasource.init.ScriptUtils.executeSqlScript(connection,new org.springframework.core.io.ClassPathResource("db/migration/V47__ai_services_models_bindings.sql"));
                UUID serviceId=UUID.randomUUID(),modelId=UUID.randomUUID();
                try(var insert=connection.prepareStatement("INSERT INTO ai_service_connections(id,name,protocol,base_url,api_key) VALUES (?,'local','ollama','http://localhost:11434/',CAST(? AS jsonb))")){
                    insert.setObject(1,serviceId);insert.setString(2,"{\"$secretRef\":\"managed:fixture-reference\"}");insert.executeUpdate();
                }
                try(var insert=connection.prepareStatement("INSERT INTO ai_models(id,service_id,model_key,name,thinking) VALUES (?,?,'model','model','off')")){insert.setObject(1,modelId);insert.setObject(2,serviceId);insert.executeUpdate();}
                try(var insert=connection.prepareStatement("INSERT INTO ai_model_bindings(purpose,model_id) VALUES ('default',?)")){insert.setObject(1,modelId);insert.executeUpdate();}
                org.springframework.jdbc.datasource.init.ScriptUtils.executeSqlScript(connection,new org.springframework.core.io.ClassPathResource("db/migration/V49__ai_model_specs_and_openai_connections.sql"));
                try(var rows=statement.executeQuery("SELECT s.id,s.protocol,s.base_url,s.api_key::text,m.id,m.reasoning_effort,m.capabilities::text,b.model_id FROM ai_service_connections s JOIN ai_models m ON m.service_id=s.id JOIN ai_model_bindings b ON b.model_id=m.id")){
                    assertThat(rows.next()).isTrue();assertThat(rows.getObject(1,UUID.class)).isEqualTo(serviceId);assertThat(rows.getString(2)).isEqualTo("openai");assertThat(rows.getString(3)).isEqualTo("http://localhost:11434/v1");assertThat(rows.getString(4)).contains("managed:fixture-reference");assertThat(rows.getObject(5,UUID.class)).isEqualTo(modelId);assertThat(rows.getString(6)).isEqualTo("none");assertThat(rows.getString(7)).contains("thinking");assertThat(rows.getObject(8,UUID.class)).isEqualTo(modelId);
                }
            }finally{connection.setSchema("public");statement.execute("DROP SCHEMA "+schema+" CASCADE");}
        }
    }

    @Test void fetchedAiCatalogPersistsAcrossReadsAndRefreshFailureOrDraftChangeKeepsSavedState() throws Exception {
        var calls=new AtomicInteger();var status=new AtomicInteger(200);var response=new AtomicReference<>("{\"data\":[{\"id\":\"fixture-model\",\"context_length\":32768},{\"id\":\"other\"}]}");
        var server=HttpServer.create(new InetSocketAddress("127.0.0.1",0),0);
        server.createContext("/",e->{calls.incrementAndGet();writeJson(e,status.get(),response.get());});server.start();
        try{
            String base="http://127.0.0.1:"+server.getAddress().getPort()+"/v1";
            var check=aiCatalog.probe(new com.unifiedmedia.cms.ai.AiCatalogService.Probe(aiDraft(null,null,base,null,null,aiModels()),null,false,false));
            var saved=aiCatalog.save(aiDraft(null,null,base,null,check.verificationToken(),aiModels()));
            assertThat(saved.modelCatalog().models()).containsExactly("fixture-model","other");
            assertThat(saved.modelCatalog().modelDetails().get("fixture-model").contextWindow()).isEqualTo(32768);
            assertThat(jdbcTemplate.queryForObject("SELECT model_catalog::text FROM ai_service_connections WHERE id=?",String.class,saved.id())).contains("fixture-model","32768");
            assertThat(aiCatalog.catalog().services().get(0).modelCatalog().models()).containsExactly("fixture-model","other");assertThat(calls).hasValue(1);
            response.set("{\"data\":[{\"id\":\"refreshed\"}]}");
            aiCatalog.probe(new com.unifiedmedia.cms.ai.AiCatalogService.Probe(aiDraft(saved.id(),saved.revision(),base,null,null,aiModels()),null,false,false));
            assertThat(aiCatalog.catalog().services().get(0).modelCatalog().models()).containsExactly("refreshed");
            assertThat(aiCatalog.catalog().services().get(0).models().get(0).modelKey()).isEqualTo("fixture-model");
            status.set(500);assertThatThrownBy(()->aiCatalog.probe(new com.unifiedmedia.cms.ai.AiCatalogService.Probe(aiDraft(saved.id(),saved.revision(),base,null,null,aiModels()),null,false,false))).isInstanceOf(ResponseStatusException.class);
            assertThat(aiCatalog.catalog().services().get(0).modelCatalog().models()).containsExactly("refreshed");
            status.set(200);response.set("{\"data\":[{\"id\":\"draft-only\"}]}");
            var changedCheck=aiCatalog.probe(new com.unifiedmedia.cms.ai.AiCatalogService.Probe(aiDraft(saved.id(),saved.revision(),base+"/other","fixture-draft-key",null,aiModels()),null,false,false));
            assertThat(aiCatalog.catalog().services().get(0).modelCatalog().models()).containsExactly("refreshed");
            var changed=aiCatalog.save(aiDraft(saved.id(),saved.revision(),base+"/other","fixture-draft-key",changedCheck.verificationToken(),aiModels()));
            assertThat(changed.modelCatalog().models()).containsExactly("draft-only");
            response.set("{\"data\":[]}");
            aiCatalog.probe(new com.unifiedmedia.cms.ai.AiCatalogService.Probe(aiDraft(changed.id(),changed.revision(),changed.baseUrl(),null,null,aiModels()),null,false,false));
            assertThat(aiCatalog.catalog().services().get(0).modelCatalog().models()).isEmpty();
            assertThat(aiCatalog.catalog().services().get(0).models()).hasSize(1);
            assertThat(objectMapper.writeValueAsString(aiCatalog.catalog())).doesNotContain("fixture-draft-key","fingerprint","$secretRef");
        }finally{server.stop(0);}
    }

    private void insertRawLlmConfig(String json) {
        try {
            Object key=objectMapper.readValue(json,Map.class).get("apiKey");
            jdbcTemplate.update("INSERT INTO ai_service_connections(id,name,protocol,base_url,api_key) VALUES (?, 'audit', 'openai', 'https://example.invalid', CAST(? AS jsonb))",UUID.randomUUID(),objectMapper.writeValueAsString(key));
        }catch(Exception e){throw new IllegalStateException(e);}
    }

    private static void writeJson(HttpExchange exchange, int status, String body) throws IOException {
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().set("Content-Type", "application/json");
        exchange.sendResponseHeaders(status, bytes.length);
        exchange.getResponseBody().write(bytes);
        exchange.close();
    }

    private static String envOr(String key, String fallback) {
        String value = System.getenv(key);
        return value != null && !value.isBlank() ? value : fallback;
    }

    private static String databaseUrl(String databaseName) {
        return ADMIN_URL.replaceAll("/[^/]*$", "/" + databaseName);
    }

    private static void createDatabase(String databaseName) {
        try (Connection connection = DriverManager.getConnection(ADMIN_URL, ADMIN_USER, ADMIN_PASSWORD);
             Statement statement = connection.createStatement()) {
            statement.execute("CREATE DATABASE " + databaseName);
        } catch (Exception e) {
            throw new IllegalStateException("无法创建 SEC-02 一次性测试数据库", e);
        }
    }

    private static void dropDatabase(String databaseName) {
        try (Connection connection = DriverManager.getConnection(ADMIN_URL, ADMIN_USER, ADMIN_PASSWORD);
             Statement statement = connection.createStatement()) {
            statement.execute("DROP DATABASE IF EXISTS " + databaseName + " WITH (FORCE)");
        } catch (Exception ignored) {
            // @AfterAll + shutdown hook best effort。
        }
    }
}
