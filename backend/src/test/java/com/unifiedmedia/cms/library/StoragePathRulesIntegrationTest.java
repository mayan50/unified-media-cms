package com.unifiedmedia.cms.library;
import com.unifiedmedia.cms.entity.*;
import com.unifiedmedia.cms.library.service.*;
import com.unifiedmedia.cms.library.model.LibraryEnums;
import com.unifiedmedia.cms.repository.*;
import com.unifiedmedia.cms.service.PipelineJobService;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.*;
import java.sql.*;
import java.nio.file.*;
import java.util.*;
import static org.assertj.core.api.Assertions.*;
@SpringBootTest
@DirtiesContext(classMode=DirtiesContext.ClassMode.AFTER_CLASS)
@TestExecutionListeners(listeners=StoragePathRulesIntegrationTest.Cleanup.class,mergeMode=TestExecutionListeners.MergeMode.MERGE_WITH_DEFAULTS)
class StoragePathRulesIntegrationTest {
 public static class Cleanup extends org.springframework.test.context.support.AbstractTestExecutionListener {
  @Override public int getOrder(){return 2500;}
  @Override public void afterTestClass(org.springframework.test.context.TestContext context){dropDb();}
 }
    private static final String ADMIN_URL = env("IT_ADMIN_URL", "jdbc:postgresql://localhost:5432/postgres");
    private static final String ADMIN_USER = env("IT_ADMIN_USERNAME", System.getProperty("user.name"));
    private static final String ADMIN_PASSWORD = env("IT_ADMIN_PASSWORD", "");
    private static final String DB_NAME = "ms_path_rules_" + UUID.randomUUID().toString().replace("-", "").substring(0, 10);

    private static String env(String k, String d) { String v = System.getenv(k); return v == null || v.isBlank() ? d : v; }

    static {
        try (Connection c = DriverManager.getConnection(ADMIN_URL, ADMIN_USER, ADMIN_PASSWORD);
             Statement st = c.createStatement()) {
            st.execute("CREATE DATABASE " + DB_NAME);
            Runtime.getRuntime().addShutdownHook(new Thread(StoragePathRulesIntegrationTest::dropDb));
        } catch (Exception e) {
            throw new IllegalStateException("无法创建一次性测试数据库", e);
        }
    }

    static void dropDb() {
        try (Connection c = DriverManager.getConnection(ADMIN_URL, ADMIN_USER, ADMIN_PASSWORD);
             Statement st = c.createStatement()) {
            st.execute("DROP DATABASE IF EXISTS " + DB_NAME);
        } catch (Exception ignored) { }
    }

    @DynamicPropertySource
    static void props(DynamicPropertyRegistry r) {
        r.add("spring.datasource.url", () -> ADMIN_URL.replaceAll("/[^/]*$", "/" + DB_NAME));
        r.add("spring.datasource.username", () -> ADMIN_USER);
        r.add("spring.datasource.password", () -> ADMIN_PASSWORD);
        r.add("cms.organizer.automation-enabled", () -> "false");
        r.add("cms.conversions.refresh.enabled", () -> "false");
        r.add("cms.covers.refresh.enabled", () -> "false");
        r.add("cms.library.cache.root", () -> java.nio.file.Path.of(System.getProperty("java.io.tmpdir"), "umc-lib-cache-" + DB_NAME).toString());
        // R1 受控模拟来源默认关闭，本类不启用；刮削链路在专门的元数据回归类验证。
        r.add("umc.library.controlled-scraper.enabled", () -> "false");
    }


 @TempDir Path temp;
 @Autowired MediaLibraryService libraries;
 @Autowired com.unifiedmedia.cms.controller.StorageRoutingController controller;
 @Autowired StorageNodeRepository nodes;
 @Autowired StorageRoutingRepository rules;
 @Autowired PipelineJobService pipeline;
 @Autowired LibraryScanJobRepository scans;
 @Autowired LibraryScanItemRepository items;
 @Autowired com.unifiedmedia.cms.service.StorageRoutingService routing;
 @Test void frozenLibraryRuleWritesOnlyToChosenRootAndSurvivesRuleEdit() throws Exception {
  rules.deleteAll();routing.refreshCache();
  var node=nodes.saveAndFlush(StorageNode.builder().name("path-fixture").providerType("LOCAL").connectionConfig("{}").isReadonly(false).isMaintaining(false).autoSwitchThreshold(0L).build());
  Path source=Files.createDirectories(temp.resolve("input")),target=Files.createDirectories(temp.resolve("output"));
  Files.writeString(source.resolve("sample.txt"),"书名：路径验证\n作者：样本作者\n第一章 开始\n正文测试内容。".repeat(10));
  var library=libraries.createLibrary("path-library",List.of("BOOK"),Map.of(),"LONG_TERM",null,null,temp.resolve("meta").toString());
  var input=libraries.addDirectory(library.getId(),node.getId(),source.toString(),"SOURCE","input");
  var output=libraries.addDirectory(library.getId(),node.getId(),target.toString(),"TARGET","output");
  rules.saveAndFlush(StorageRouting.builder().mediaCategory("ALL").attachmentRole("ALL").pathTemplate("global/{{material.fileName}}").priority(100).build());
  var local=rules.saveAndFlush(StorageRouting.builder().libraryId(library.getId()).mediaCategory("BOOK").attachmentRole("ALL").pathTemplate("library/{{asset.title}}/{{material.fileName}}").priority(-5).build());routing.refreshCache();
  long count=rules.count();
  assertThatThrownBy(() -> controller.create(Map.of("mediaCategory","BOOK","pathTemplate","../outside"))).isInstanceOf(RuntimeException.class);
  assertThatThrownBy(() -> controller.create(Map.of("mediaCategory","BOOK","pathTemplate","{{unknown.value}}"))).isInstanceOf(IllegalArgumentException.class);
  assertThat(rules.count()).isEqualTo(count);
  var relativeOnly=controller.create(Map.of("mediaCategory","BOOK","pathTemplate","global/{{material.fileName}}","priority",100));
  assertThatThrownBy(() -> controller.create(Map.of("mediaCategory","BOOK","pathTemplate","duplicate/{{material.fileName}}"))).isInstanceOf(org.springframework.web.server.ResponseStatusException.class);
  assertThat(relativeOnly.getPrimaryNodeId()).isNull();assertThat(relativeOnly.getOutputDirectory()).isNull();
  var job=pipeline.submitLibraryScanJob("frozen-path",new LibraryScanRequest(library.getId(),input.getId(),output.getId(),"COPY","MANUAL","LIBRARY",null,null));
  local.setPathTemplate("changed/{{material.fileName}}");rules.saveAndFlush(local);routing.refreshCache();
  var run=pipeline.startRun(job.id());pipeline.executeRun(run.getId());
  var internal=scans.findByPipelineJobId(job.id()).orElseThrow();
  assertThat(internal.getStatus()).isEqualTo("SUCCESS");
  var item=items.findByJobIdOrderByRelativePathAsc(internal.getId()).get(0);
  String actual=(String)item.getOutcome().get("remotePath");
  assertThat(Path.of(actual)).startsWith(target.resolve("library")).exists();
  assertThat(Files.readAllBytes(Path.of(actual))).isEqualTo(Files.readAllBytes(source.resolve("sample.txt")));
  assertThat(Files.exists(target.resolve("global"))).isFalse();assertThat(Files.exists(target.resolve("changed"))).isFalse();
  assertThat(routing.templateForTarget(node.getId(),target.toString(),"BOOK")).isEqualTo("changed/{{material.fileName}}");
  assertThat(routing.templateForTarget(node.getId(),temp.resolve("temporary-output").toString(),"BOOK")).isEqualTo("global/{{material.fileName}}");
 }
}
