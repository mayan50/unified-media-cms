package com.unifiedmedia.cms.service;

import com.unifiedmedia.cms.entity.*;
import com.unifiedmedia.cms.enums.CharacterType;
import com.unifiedmedia.cms.exception.GlobalExceptionHandler;
import com.unifiedmedia.cms.repository.*;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;

import java.nio.file.*;
import java.sql.*;
import java.util.*;

import static org.assertj.core.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * 作品正常删除的完整性回归（真实 PostgreSQL，独立随机库，中性最小 fixture）。
 *
 * 故障背景：删除 asset_files 时被 collection_files_asset_file_id_fkey 阻断，接口误报
 * “数据唯一性冲突”；asset_characters 也没有随作品删除。这里的 fixture 只有两张中性
 * 作品、各自的收藏组/文件/人物，不导入任何用户原书或已清理的业务资料。
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc
@org.springframework.test.annotation.DirtiesContext(classMode = org.springframework.test.annotation.DirtiesContext.ClassMode.AFTER_CLASS)
class AssetDeletionIntegrityIntegrationTest {
    static final String ADMIN = System.getenv().getOrDefault("IT_ADMIN_URL", "jdbc:postgresql://localhost:5432/postgres");
    static final String USER = System.getenv().getOrDefault("IT_ADMIN_USERNAME", System.getProperty("user.name"));
    static final String PASSWORD = System.getenv().getOrDefault("IT_ADMIN_PASSWORD", "");
    static final String DB = "asset_delete_it_" + UUID.randomUUID().toString().replace("-", "").substring(0, 10);
    static final Path ROOT;
    static final Path PLUGINS;
    static {
        try {
            ROOT = Files.createTempDirectory("asset-delete-it-");
            PLUGINS = com.unifiedmedia.cms.plugin.PluginTestCatalog.stageBuiltPlugins(ROOT.resolve("plugins"));
            try (var c = DriverManager.getConnection(ADMIN, USER, PASSWORD); var s = c.createStatement()) { s.execute("CREATE DATABASE " + DB); }
            Runtime.getRuntime().addShutdownHook(new Thread(AssetDeletionIntegrityIntegrationTest::drop));
        } catch (Exception e) { throw new IllegalStateException("无法创建隔离测试环境", e); }
    }
    @DynamicPropertySource static void properties(DynamicPropertyRegistry r) {
        r.add("cms.plugin.dir", () -> PLUGINS.toString());
        r.add("cms.organizer.automation-enabled", () -> "false");
        r.add("server.address", () -> "127.0.0.1");
        r.add("cms.security.secrets.master-key", () -> Base64.getEncoder().encodeToString(new byte[32]));
        r.add("spring.datasource.url", () -> ADMIN.substring(0, ADMIN.lastIndexOf('/') + 1) + DB);
        r.add("spring.datasource.username", () -> USER);
        r.add("spring.datasource.password", () -> PASSWORD);
        r.add("cms.content.root", () -> ROOT.resolve("managed").toString());
        r.add("cms.covers.refresh.enabled", () -> "false");
        r.add("cms.maintenance.enabled", () -> "false");
    }
    static void drop() {
        try (var c = DriverManager.getConnection(ADMIN, USER, PASSWORD); var s = c.createStatement()) { s.execute("DROP DATABASE IF EXISTS " + DB + " WITH (FORCE)"); }
        catch (Exception ignored) { }
    }
    @AfterAll static void cleanup() throws Exception {
        drop();
        try (var paths = Files.walk(ROOT)) { for (var p : paths.sorted(Comparator.reverseOrder()).toList()) Files.deleteIfExists(p); }
    }

    private static final String SHA = "0123456789abcdef".repeat(4);

    @Autowired AssetService service;
    @Autowired AssetRepository assetRows;
    @Autowired AssetFileRepository fileRows;
    @Autowired CollectionGroupRepository groupRows;
    @Autowired CollectionFileRepository groupFileRows;
    @Autowired AssetCharacterRepository characterRows;
    @Autowired MediaLibraryRepository libraries;
    @Autowired StorageNodeRepository nodes;
    @Autowired JdbcTemplate jdbc;
    @Autowired MockMvc mvc;

    private record Fixture(UUID first, UUID firstFile, UUID firstGroup, UUID second, UUID secondFile, UUID secondGroup) {}

    /** 两张中性作品各自持有收藏组、正式文件与人物；shared=true 时把第一份文件登记到第二张作品的组里。 */
    private Fixture fixture(boolean shared) {
        String marker = UUID.randomUUID().toString().substring(0, 8);
        var library = libraries.saveAndFlush(MediaLibrary.builder().name("删除回归库" + marker)
                .allowedMediaTypes(List.of("BOOK")).metadataRetention("LONG_TERM")
                .localMetadataRoot(ROOT.resolve("meta-" + marker).toString()).build());
        var node = nodes.saveAndFlush(StorageNode.builder().name("中性本地节点" + marker)
                .providerType("LOCAL").connectionConfig("{}").build());
        var first = assetRows.saveAndFlush(Asset.builder().title("中性甲" + marker).mediaType("DOCUMENT").titleProvisional(false).build());
        var second = assetRows.saveAndFlush(Asset.builder().title("中性乙" + marker).mediaType("DOCUMENT").titleProvisional(false).build());
        var firstFile = fileRows.saveAndFlush(AssetFile.builder().assetId(first.getId()).storageNodeId(node.getId())
                .remotePath("neutral/" + marker + "/a.txt").fileName("a.txt").mimeType("text/plain")
                .mediaCategory("BOOK").mediaFormat("TXT").fileSize(12L).mediaDetails(Map.of()).build());
        var secondFile = fileRows.saveAndFlush(AssetFile.builder().assetId(second.getId()).storageNodeId(node.getId())
                .remotePath("neutral/" + marker + "/b.txt").fileName("b.txt").mimeType("text/plain")
                .mediaCategory("BOOK").mediaFormat("TXT").fileSize(12L).mediaDetails(Map.of()).build());
        var firstGroup = groupRows.saveAndFlush(CollectionGroup.builder().libraryId(library.getId()).assetId(first.getId())
                .title("中性甲" + marker).workKey("work-a-" + marker).groupKey("g-a-" + marker)
                .organizationMode("SINGLE").syncState("SYNCED").status("ACTIVE").build());
        var secondGroup = groupRows.saveAndFlush(CollectionGroup.builder().libraryId(library.getId()).assetId(second.getId())
                .title("中性乙" + marker).workKey("work-b-" + marker).groupKey("g-b-" + marker)
                .organizationMode("SINGLE").syncState("SYNCED").status("ACTIVE").build());
        groupFileRows.saveAndFlush(CollectionFile.builder().groupId(shared ? secondGroup.getId() : firstGroup.getId())
                .assetFileId(firstFile.getId()).fileRole("FORMAL_MEDIA").contentSha256(SHA).build());
        groupFileRows.saveAndFlush(CollectionFile.builder().groupId(secondGroup.getId())
                .assetFileId(secondFile.getId()).fileRole("FORMAL_MEDIA").contentSha256(SHA).build());
        characterRows.saveAndFlush(AssetCharacter.builder().assetId(first.getId()).characterName("人物甲" + marker)
                .characterType(CharacterType.PROTAGONIST).sortOrder(0).build());
        characterRows.saveAndFlush(AssetCharacter.builder().assetId(second.getId()).characterName("人物乙" + marker)
                .characterType(CharacterType.PROTAGONIST).sortOrder(0).build());
        return new Fixture(first.getId(), firstFile.getId(), firstGroup.getId(), second.getId(), secondFile.getId(), secondGroup.getId());
    }

    private long count(String sql, Object... args) {
        Long value = jdbc.queryForObject(sql, Long.class, args);
        return value == null ? 0 : value;
    }

    @Test
    void deleteAssetRemovesItsCollectionBindingsAndCharactersWithoutTouchingTheOtherWork() {
        var f = fixture(false);
        String secondPath = fileRows.findById(f.secondFile()).orElseThrow().getRemotePath();

        assertThatCode(() -> service.deleteAsset(f.first())).doesNotThrowAnyException();

        assertThat(assetRows.existsById(f.first())).isFalse();
        assertThat(fileRows.existsById(f.firstFile())).isFalse();
        assertThat(groupRows.existsById(f.firstGroup())).isFalse();
        assertThat(count("select count(*) from collection_files where asset_file_id=?", f.firstFile())).isZero();
        assertThat(count("select count(*) from asset_characters where asset_id=?", f.first())).isZero();
        // 另一作品及其受管记录、原文件定位全部不变。
        assertThat(assetRows.existsById(f.second())).isTrue();
        assertThat(groupRows.existsById(f.secondGroup())).isTrue();
        assertThat(fileRows.findById(f.secondFile()).orElseThrow().getRemotePath()).isEqualTo(secondPath);
        assertThat(count("select count(*) from collection_files where asset_file_id=?", f.secondFile())).isEqualTo(1);
        assertThat(count("select count(*) from asset_characters where asset_id=?", f.second())).isEqualTo(1);
    }

    @Test
    void deleteAssetRejectsSharedCollectionReferenceWithAnActionableReasonAndRollsBack() {
        var f = fixture(true);

        assertThatThrownBy(() -> service.deleteAsset(f.first()))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("其他收藏组引用");

        assertThat(assetRows.existsById(f.first())).isTrue();
        assertThat(fileRows.existsById(f.firstFile())).isTrue();
        assertThat(groupRows.existsById(f.secondGroup())).isTrue();
        assertThat(count("select count(*) from collection_files where asset_file_id=?", f.firstFile())).isEqualTo(1);
        assertThat(count("select count(*) from asset_characters where asset_id=?", f.first())).isEqualTo(1);
    }

    @Test
    void removeFromLibraryReportsSharedReferenceWithoutRemovingEitherWork() throws Exception {
        var f = fixture(true);

        mvc.perform(delete("/api/assets/{id}", f.first()))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.message").value("作品文件仍被其他收藏组引用，请先解除关联后再删除"));

        assertThat(assetRows.existsById(f.first())).isTrue();
        assertThat(assetRows.existsById(f.second())).isTrue();
        assertThat(fileRows.existsById(f.firstFile())).isTrue();
        assertThat(groupRows.existsById(f.firstGroup())).isTrue();
        assertThat(groupRows.existsById(f.secondGroup())).isTrue();
        assertThat(count("select count(*) from collection_files where group_id=? and asset_file_id=?",
                f.secondGroup(), f.firstFile())).isEqualTo(1);
    }

    @Test
    void dataIntegrityErrorsDistinguishForeignKeyReferencesFromUniqueConflicts() {
        var handler = new GlobalExceptionHandler();
        var foreignKey = handler.handleDataIntegrity(new DataIntegrityViolationException(
                "ERROR: update or delete on table \"asset_files\" violates foreign key constraint "
                        + "\"collection_files_asset_file_id_fkey\" on table \"collection_files\""));
        assertThat(foreignKey.getBody()).isNotNull();
        assertThat(foreignKey.getBody().get("message").toString()).contains("引用").doesNotContain("唯一性");
        var unique = handler.handleDataIntegrity(new DataIntegrityViolationException(
                "ERROR: duplicate key value violates unique constraint \"cg_unique_group_key\""));
        assertThat(unique.getBody()).isNotNull();
        assertThat(unique.getBody().get("message").toString()).contains("名称已存在");
    }
}
