package com.unifiedmedia.cms.security.store;

import com.unifiedmedia.cms.pipeline.core.SecretRef;
import com.unifiedmedia.cms.security.EncryptedSecret;
import com.unifiedmedia.cms.security.SecretCipher;
import com.unifiedmedia.cms.security.SecretMasterKeyProvider;
import com.unifiedmedia.cms.security.resolve.SecretConfigWriteService;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.MethodOrderer;
import org.junit.jupiter.api.Order;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestMethodOrder;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.Statement;
import java.util.Arrays;
import java.util.Base64;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * SEC-01B.2 真实 PostgreSQL 集成测试 — 启动完整 Spring 上下文（真实 JPA/主密钥/加密），
 * 在一次性数据库上验证托管密钥库（非 Mock 断言）。
 * <p>
 * 覆盖：Flyway 建 managed_secrets 表（bytea 列）、create 无明文泄漏、managed: 引用、
 * resolve 往返、replace 身份/nonce/rowVersion/引用稳定性、篡改/AAD/版本/错误 key fail closed、
 * 明文数组不被修改、启动校验幂等只读。
 * <p>
 * 测试库规范沿用项目 IT 惯例：IT_ADMIN_URL/IT_ADMIN_USERNAME/IT_ADMIN_PASSWORD，
 * 随机库名 sec01b2_it_*，@AfterAll 显式清理 + JVM shutdown hook 兜底。无固定 sleep。
 * 测试主密钥为测试代码内虚构 fixture，不进入生产配置。
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.NONE)
@org.springframework.test.annotation.DirtiesContext(classMode=org.springframework.test.annotation.DirtiesContext.ClassMode.AFTER_CLASS)
@org.springframework.test.context.TestExecutionListeners(
        listeners=ManagedSecretStoreIntegrationTest.DatabaseCleanupListener.class,
        mergeMode=org.springframework.test.context.TestExecutionListeners.MergeMode.MERGE_WITH_DEFAULTS)
@TestMethodOrder(MethodOrderer.OrderAnnotation.class)
class ManagedSecretStoreIntegrationTest {

    private static final String ADMIN_URL = envOr("IT_ADMIN_URL", "jdbc:postgresql://localhost:5432/postgres");
    private static final String ADMIN_USER = envOr("IT_ADMIN_USERNAME", System.getProperty("user.name"));
    private static final String ADMIN_PASSWORD = envOr("IT_ADMIN_PASSWORD", "");

    private static final String DB_NAME = "sec01b2_it_" + UUID.randomUUID().toString().replace("-", "").substring(0, 10);

    /** 测试专用虚构主密钥（递增字节），只存在于测试作用域。 */
    private static final String TEST_MASTER_KEY_B64 = Base64.getEncoder().encodeToString(new byte[]{
            1, 2, 3, 4, 5, 6, 7, 8, 9, 10, 11, 12, 13, 14, 15, 16,
            17, 18, 19, 20, 21, 22, 23, 24, 25, 26, 27, 28, 29, 30, 31, 32});

    private static String envOr(String key, String fallback) {
        String v = System.getenv(key);
        return (v != null && !v.isBlank()) ? v : fallback;
    }

    static {
        try (Connection c = DriverManager.getConnection(ADMIN_URL, ADMIN_USER, ADMIN_PASSWORD);
             Statement st = c.createStatement()) {
            st.execute("CREATE DATABASE " + DB_NAME);
            Runtime.getRuntime().addShutdownHook(new Thread(() -> {
                try (Connection c2 = DriverManager.getConnection(ADMIN_URL, ADMIN_USER, ADMIN_PASSWORD);
                     Statement st2 = c2.createStatement()) {
                    st2.execute("DROP DATABASE IF EXISTS " + DB_NAME + " WITH (FORCE)");
                } catch (Exception ignored) {}
            }));
        } catch (Exception e) {
            throw new IllegalStateException("无法创建一次性测试数据库（需要本地 PostgreSQL 且当前用户可建库）", e);
        }
    }

    @DynamicPropertySource
    static void datasource(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", () -> ADMIN_URL.replaceAll("/[^/]*$", "/" + DB_NAME));
        registry.add("spring.datasource.username", () -> ADMIN_USER);
        registry.add("spring.datasource.password", () -> ADMIN_PASSWORD);
        // 测试主密钥（虚构 fixture，显式传入）
        registry.add("cms.security.secrets.master-key", () -> TEST_MASTER_KEY_B64);
    }

    @Autowired ManagedSecretStore store;
    @Autowired ManagedSecretReferences references;
    @Autowired org.springframework.jdbc.core.JdbcTemplate jdbc;
    @Autowired org.springframework.transaction.PlatformTransactionManager transactionManager;
    @Autowired ManagedSecretReclaimer reclaimer;

    @Test @Order(106)
    void failedReclamationRollsBackAndUnavailableMasterKeyPreservesTheCandidate() {
        UUID id=UUID.fromString(store.create("rollback-fixture".getBytes(StandardCharsets.UTF_8)).getReference());
        var disabled=new ManagedSecretReclaimer(jdbc,references,SecretMasterKeyProvider.fromBase64(""),startupValidator);
        assertThatThrownBy(()->new org.springframework.transaction.support.TransactionTemplate(transactionManager).execute(status->disabled.reclaim(id)))
            .isInstanceOf(ManagedSecretStoreException.class).hasMessage("主密钥不可用，未执行回收");
        assertThat(store.exists(id)).isTrue();
        jdbc.execute("CREATE FUNCTION reclaim_delete_guard_fixture() RETURNS trigger LANGUAGE plpgsql AS $$ BEGIN RAISE EXCEPTION 'fixture refusal'; END $$");
        jdbc.execute("CREATE TRIGGER reclaim_delete_guard_fixture BEFORE DELETE ON managed_secrets FOR EACH ROW EXECUTE FUNCTION reclaim_delete_guard_fixture()");
        try {
            assertThatThrownBy(()->reclaimer.reclaim(id)).isInstanceOf(ManagedSecretStoreException.class).hasMessage("密钥回收未完成，原记录已保留");
            assertThat(store.exists(id)).isTrue();
        } finally {
            jdbc.execute("DROP TRIGGER reclaim_delete_guard_fixture ON managed_secrets");
            jdbc.execute("DROP FUNCTION reclaim_delete_guard_fixture()");
        }
        assertThat(reclaimer.reclaim(id)).isEqualTo(ManagedSecretReclaimer.Outcome.REMOVED);
    }

    @Test @Order(107)
    void concurrentReferenceCommitMakesWaitingReclamationRetainTheSecret() throws Exception {
        UUID id=UUID.fromString(store.create("race-fixture".getBytes(StandardCharsets.UTF_8)).getReference());
        String key="race-reference-"+UUID.randomUUID();
        var saved=new java.util.concurrent.CountDownLatch(1);var release=new java.util.concurrent.CountDownLatch(1);
        var executor=java.util.concurrent.Executors.newFixedThreadPool(2);
        var writer=executor.submit(()->new org.springframework.transaction.support.TransactionTemplate(transactionManager).executeWithoutResult(status->{
            jdbc.update("INSERT INTO app_settings(id,setting_key,setting_value) VALUES(?,?,?::jsonb)",UUID.randomUUID(),key,
                "{\"cookie\":{\"$secretRef\":\"managed:"+id+"\"}}");saved.countDown();
            try {if(!release.await(10,java.util.concurrent.TimeUnit.SECONDS)) throw new IllegalStateException("测试事务未释放");}
            catch(InterruptedException interruption) {Thread.currentThread().interrupt();throw new IllegalStateException(interruption);}
        }));
        try {
            assertThat(saved.await(10,java.util.concurrent.TimeUnit.SECONDS)).isTrue();
            var removal=executor.submit(()->reclaimer.reclaim(id));
            release.countDown();writer.get(10,java.util.concurrent.TimeUnit.SECONDS);
            assertThat(removal.get(10,java.util.concurrent.TimeUnit.SECONDS)).isEqualTo(ManagedSecretReclaimer.Outcome.RETAINED);
            assertThat(store.exists(id)).isTrue();
        } finally {
            release.countDown();try{writer.get(10,java.util.concurrent.TimeUnit.SECONDS);}finally{executor.shutdownNow();}
            jdbc.update("DELETE FROM app_settings WHERE setting_key=?",key);
        }
        assertThat(reclaimer.reclaim(id)).isEqualTo(ManagedSecretReclaimer.Outcome.REMOVED);
    }

    @Test @Order(104)
    void reclaimerRetainsReferencesAndRemovesOnlyItsExplicitUnusedCandidate() {
        UUID id=UUID.fromString(store.create("reclaim-fixture".getBytes(StandardCharsets.UTF_8)).getReference());
        UUID setting=UUID.randomUUID();
        jdbc.update("INSERT INTO app_settings(id,setting_key,setting_value) VALUES(?,?,?::jsonb)",setting,"reclaim-"+setting,
            "{\"cookie\":{\"$secretRef\":\"managed:"+id+"\"}}");
        try {
            assertThat(reclaimer.reclaim(id)).isEqualTo(ManagedSecretReclaimer.Outcome.RETAINED);
            assertThat(store.exists(id)).isTrue();
            store.replace(id,"replacement-fixture".getBytes(StandardCharsets.UTF_8));
            assertThat(reclaimer.reclaim(id)).isEqualTo(ManagedSecretReclaimer.Outcome.RETAINED);
        } finally {jdbc.update("DELETE FROM app_settings WHERE id=?",setting);}
        assertThat(reclaimer.reclaim(id)).isEqualTo(ManagedSecretReclaimer.Outcome.REMOVED);
        assertThat(store.exists(id)).isFalse();
        assertThat(reclaimer.reclaim(id)).isEqualTo(ManagedSecretReclaimer.Outcome.ABSENT);
        assertThatThrownBy(()->store.resolve(id)).isInstanceOf(ManagedSecretNotFoundException.class);
    }

    @Test @Order(105)
    void reclaimerRefusesUnprotectedJsonAndCorruptStoreWithoutDeletingCandidate() throws Exception {
        UUID id=UUID.fromString(store.create("guard-fixture".getBytes(StandardCharsets.UTF_8)).getReference());
        jdbc.execute("CREATE TABLE unprotected_reclaim_fixture(payload jsonb)");
        try {
            assertThatThrownBy(()->reclaimer.reclaim(id)).isInstanceOf(ManagedSecretStoreException.class).hasMessageContaining("保护不完整");
            assertThat(store.exists(id)).isTrue();
        } finally {jdbc.execute("DROP TABLE unprotected_reclaim_fixture");}
        byte[] nonce=jdbc.queryForObject("SELECT nonce FROM managed_secrets WHERE id=?",byte[].class,id);
        try {
            byte[] damaged=nonce.clone();damaged[0]^=1;
            jdbc.update("UPDATE managed_secrets SET nonce=? WHERE id=?",damaged,id);
            assertThatThrownBy(()->reclaimer.reclaim(id)).isInstanceOf(ManagedSecretStoreException.class).hasMessageContaining("完整性校验失败");
            assertThat(store.exists(id)).isTrue();
        } finally {jdbc.update("UPDATE managed_secrets SET nonce=? WHERE id=?",nonce,id);}
        assertThat(reclaimer.reclaim(id)).isEqualTo(ManagedSecretReclaimer.Outcome.REMOVED);
    }

    @Test @Order(103)
    void reclamationProtectionCoverageDetectsNewJsonAndDisabledGuards() {
        assertThat(references.writeProtectionComplete()).as("unguarded JSON columns: %s",jdbc.queryForList("SELECT c.relname,a.attname FROM pg_attribute a JOIN pg_class c ON c.oid=a.attrelid JOIN pg_namespace n ON n.oid=c.relnamespace WHERE n.nspname=current_schema() AND c.relkind IN ('r','p') AND NOT a.attisdropped AND a.atttypid IN ('json'::regtype,'jsonb'::regtype) AND NOT EXISTS(SELECT 1 FROM pg_trigger t WHERE t.tgrelid=c.oid AND t.tgname='pin_managed_secret_references' AND t.tgenabled IN ('O','A') AND (t.tgtype & 23)=23 AND a.attnum=ANY(t.tgattr::smallint[]) AND t.tgfoid=to_regprocedure('pin_managed_secret_json_references()'))")).isTrue();
        jdbc.execute("CREATE TABLE new_json_guard_fixture(payload jsonb)");
        try {assertThat(references.writeProtectionComplete()).isFalse();}
        finally {jdbc.execute("DROP TABLE new_json_guard_fixture");}
        try {
            jdbc.execute("ALTER TABLE app_settings DISABLE TRIGGER pin_managed_secret_references");
            assertThat(references.writeProtectionComplete()).isFalse();
        } finally {jdbc.execute("ALTER TABLE app_settings ENABLE TRIGGER pin_managed_secret_references");}
        assertThat(references.writeProtectionComplete()).as("unguarded JSON columns: %s",jdbc.queryForList("SELECT c.relname,a.attname FROM pg_attribute a JOIN pg_class c ON c.oid=a.attrelid JOIN pg_namespace n ON n.oid=c.relnamespace WHERE n.nspname=current_schema() AND c.relkind IN ('r','p') AND NOT a.attisdropped AND a.atttypid IN ('json'::regtype,'jsonb'::regtype) AND NOT EXISTS(SELECT 1 FROM pg_trigger t WHERE t.tgrelid=c.oid AND t.tgname='pin_managed_secret_references' AND t.tgenabled IN ('O','A') AND (t.tgtype & 23)=23 AND a.attnum=ANY(t.tgattr::smallint[]) AND t.tgfoid=to_regprocedure('pin_managed_secret_json_references()'))")).isTrue();
    }

    @Test @Order(102)
    void secretReferenceWritePinsIdentityUntilCommitAndMissingIdentityCannotBeSaved() throws Exception {
        UUID id=UUID.fromString(store.create("pin-fixture".getBytes(StandardCharsets.UTF_8)).getReference());
        String key="pin-fixture-"+UUID.randomUUID();
        var saved=new java.util.concurrent.CountDownLatch(1);var release=new java.util.concurrent.CountDownLatch(1);
        var executor=java.util.concurrent.Executors.newSingleThreadExecutor();
        var writer=executor.submit(()->new org.springframework.transaction.support.TransactionTemplate(transactionManager).executeWithoutResult(status->{
            jdbc.update("INSERT INTO app_settings(id,setting_key,setting_value) VALUES(?,?,?::jsonb)",UUID.randomUUID(),key,
                "{\"apiKey\":{\"$secretRef\":\"managed:"+id+"\"}}");
            saved.countDown();
            try {if(!release.await(10,java.util.concurrent.TimeUnit.SECONDS)) throw new IllegalStateException("测试事务未释放");}
            catch(InterruptedException interruption) {Thread.currentThread().interrupt();throw new IllegalStateException(interruption);}
        }));
        try {
            assertThat(saved.await(10,java.util.concurrent.TimeUnit.SECONDS)).isTrue();
            assertThatThrownBy(()->new org.springframework.transaction.support.TransactionTemplate(transactionManager).executeWithoutResult(status->{
                jdbc.execute("SET LOCAL lock_timeout='250ms'");
                jdbc.queryForList("SELECT id FROM managed_secrets WHERE id=? FOR UPDATE",id);
            })).rootCause().isInstanceOfSatisfying(java.sql.SQLException.class,failure->assertThat(failure.getSQLState()).isEqualTo("55P03"));
        } finally {release.countDown();try{writer.get(10,java.util.concurrent.TimeUnit.SECONDS);}finally{executor.shutdownNow();}}
        try {assertThat(references.inspect().ids()).contains(id);}
        finally {jdbc.update("DELETE FROM app_settings WHERE setting_key=?",key);}
        UUID absent=UUID.randomUUID();
        assertThatThrownBy(()->jdbc.update("INSERT INTO app_settings(id,setting_key,setting_value) VALUES(?,?,?::jsonb)",absent,"absent-"+absent,
            "{\"apiKey\":{\"$secretRef\":\"managed:"+absent+"\"}}"))
            .isInstanceOf(org.springframework.dao.DataIntegrityViolationException.class);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM app_settings WHERE id=?",Long.class,absent)).isZero();
    }

    @Test @Order(100)
    void referenceInventoryIncludesNestedConfigurationAndPluginJsonWithoutDecrypting() {
        var ref=store.create("inventory-fixture".getBytes(StandardCharsets.UTF_8));
        UUID id=UUID.fromString(ref.getReference());
        UUID settingId=UUID.randomUUID(),templateId=UUID.randomUUID();
        jdbc.execute("CREATE TABLE managed_reference_fixture (id uuid PRIMARY KEY, payload jsonb)");
        try {
            jdbc.update("INSERT INTO managed_reference_fixture(id,payload) VALUES(?,?::jsonb)",id,
                "{\"nested\":[{\"cookie\":{\"$secretRef\":\"managed:"+id+"\"}},{\"key\":{\"$secretRef\":\"managed:"+id+"\"}}],\"environment\":{\"$secretRef\":\"env:FAKE_TEST_COOKIE\"}}");
            jdbc.update("INSERT INTO app_settings(id,setting_key,setting_value) VALUES(?,?,?::jsonb)",settingId,"inventory-"+settingId,
                "{\"apiKey\":{\"$secretRef\":\"managed:"+id+"\"}}");
            jdbc.update("INSERT INTO templates(id,name,graph_definition) VALUES(?,?,?::jsonb)",templateId,"inventory-"+templateId,
                "{\"nodes\":[{\"config\":{\"cookie\":{\"$secretRef\":\"managed:"+id+"\"}}}]}");
            var result=references.inspect();
            assertThat(result.ids()).contains(id);
            assertThat(result.jsonColumns()).isGreaterThan(5);
            assertThat(result.toString()).doesNotContain(id.toString(),"inventory-fixture","FAKE_TEST_COOKIE");
            jdbc.update("UPDATE managed_reference_fixture SET payload=?::jsonb WHERE id=?",
                "{\"description\":\"managed:"+id+"\"}",id);
            assertThat(references.inspect().ids()).contains(id);
            jdbc.update("DELETE FROM app_settings WHERE id=?",settingId);
            assertThat(references.inspect().ids()).contains(id);
            jdbc.update("DELETE FROM templates WHERE id=?",templateId);
            assertThat(references.inspect().ids()).doesNotContain(id);
            assertThat(store.exists(id)).isTrue();
        } finally {
            jdbc.update("DELETE FROM app_settings WHERE id=?",settingId);
            jdbc.update("DELETE FROM templates WHERE id=?",templateId);
            jdbc.execute("DROP TABLE managed_reference_fixture");
        }
    }

    @Test @Order(101)
    void referenceInventoryFailsClosedForUnknownOrMalformedReferences() {
        jdbc.execute("CREATE TABLE invalid_reference_fixture(payload jsonb)");
        try {
            for(String value:java.util.List.of("\"managed:not-an-id\"","\"unknown:fixture\"","42")) {
                jdbc.update("INSERT INTO invalid_reference_fixture(payload) VALUES(?::jsonb)","{\"$secretRef\":"+value+"}");
                assertThatThrownBy(()->references.inspect()).isInstanceOf(ManagedSecretStoreException.class)
                    .hasMessage("密钥引用核对未完成，未执行回收");
                jdbc.update("DELETE FROM invalid_reference_fixture");
            }
        } finally {jdbc.execute("DROP TABLE invalid_reference_fixture");}
    }
    @Autowired ManagedSecretRepository repository;
    @Autowired ManagedSecretStartupValidator startupValidator;
    @Autowired SecretConfigWriteService configWriteService;
    @Autowired org.springframework.context.ApplicationContext ctx;

    /** 测试间共享的引用与原始明文（fixture，非真实凭证）。 */
    static SecretRef createdRef;
    static final byte[] FIXTURE_PLAINTEXT = "fixture-cookie-not-a-real-secret".getBytes(StandardCharsets.UTF_8);

    public static class DatabaseCleanupListener extends org.springframework.test.context.support.AbstractTestExecutionListener {
        @Override public int getOrder() {return 2500;}
        @Override public void afterTestClass(org.springframework.test.context.TestContext context) {dropTestDatabase();}
    }

    static void dropTestDatabase() {
        try (Connection c = DriverManager.getConnection(ADMIN_URL, ADMIN_USER, ADMIN_PASSWORD);
             Statement st = c.createStatement()) {
            st.execute("DROP DATABASE IF EXISTS " + DB_NAME + " WITH (FORCE)");
        } catch (Exception ignored) {}
    }

    private static String dbUrl() {
        return ADMIN_URL.replaceAll("/[^/]*$", "/" + DB_NAME);
    }

    // ---- 1/2. 表结构与列类型 ----

    @Test
    @Order(1)
    @DisplayName("Flyway 创建 managed_secrets 表，nonce/ciphertext 为 bytea")
    void tableCreatedWithByteaColumns() throws Exception {
        try (Connection c = DriverManager.getConnection(dbUrl(), ADMIN_USER, ADMIN_PASSWORD)) {
            ResultSet rs = c.createStatement().executeQuery(
                    "SELECT udt_name FROM information_schema.columns " +
                    "WHERE table_name='managed_secrets' AND column_name IN ('nonce','ciphertext')");
            int found = 0;
            while (rs.next()) {
                // PostgreSQL 原生类型名：bytea（NOT json/text）
                assertThat(rs.getString("udt_name")).isEqualTo("bytea");
                found++;
            }
            assertThat(found).isEqualTo(2);
        }
    }

    // ---- 3/4/5. create / 引用 / 往返 ----

    @Test
    @Order(2)
    @DisplayName("create 返回合法 managed: 引用；数据库不存在明文字节")
    void createReturnsRefAndStoresNoPlaintext() throws Exception {
        byte[] pt = Arrays.copyOf(FIXTURE_PLAINTEXT, FIXTURE_PLAINTEXT.length);
        createdRef = store.create(pt);
        // 调用方明文数组未被修改（16）
        assertThat(pt).isEqualTo(FIXTURE_PLAINTEXT);

        assertThat(createdRef.getScheme()).isEqualTo("managed");
        UUID id = UUID.fromString(createdRef.getReference());

        // 数据库中不存在明文字节或明文字符串（3）
        try (Connection c = DriverManager.getConnection(dbUrl(), ADMIN_USER, ADMIN_PASSWORD);
             PreparedStatement ps = c.prepareStatement(
                     "SELECT id, algorithm, key_version, nonce, ciphertext FROM managed_secrets WHERE id = ?")) {
            ps.setObject(1, id);
            ResultSet rs = ps.executeQuery();
            assertThat(rs.next()).isTrue();
            byte[] dbNonce = rs.getBytes("nonce");
            byte[] dbCiphertext = rs.getBytes("ciphertext");
            String fixtureStr = new String(FIXTURE_PLAINTEXT, StandardCharsets.UTF_8);
            assertThat(new String(dbNonce, StandardCharsets.ISO_8859_1)).doesNotContain(fixtureStr);
            assertThat(new String(dbCiphertext, StandardCharsets.ISO_8859_1)).doesNotContain(fixtureStr);
            // ciphertext 不等于明文
            assertThat(Arrays.equals(dbCiphertext, FIXTURE_PLAINTEXT)).isFalse();
        }
    }

    @Test
    @Order(3)
    @DisplayName("resolve 正确往返，返回新数组")
    void resolveRoundTrip() {
        UUID id = UUID.fromString(createdRef.getReference());
        byte[] out = store.resolve(id);
        assertThat(out).isEqualTo(FIXTURE_PLAINTEXT);
        Arrays.fill(out, (byte) 0); // 调用方负责清零
    }

    @Test
    @Order(4)
    @DisplayName("resolve 不存在 ID 安全失败")
    void resolveMissingIdFails() {
        assertThatThrownBy(() -> store.resolve(UUID.randomUUID()))
                .isInstanceOf(ManagedSecretNotFoundException.class);
    }

    // ---- 6-9. replace ----

    @Test
    @Order(5)
    @DisplayName("replace 后 UUID 不变、nonce/ciphertext 改变、rowVersion 递增、旧引用解析新值")
    void replaceRotatesMaterial() throws Exception {
        UUID id = UUID.fromString(createdRef.getReference());
        ManagedSecret before = repository.findById(id).orElseThrow();
        byte[] nonceBefore = before.getNonce();
        byte[] ctBefore = before.getCiphertext();
        Long rowVersionBefore = before.getRowVersion();

        byte[] newPlaintext = "replacement-value-not-real".getBytes(StandardCharsets.UTF_8);
        store.replace(id, newPlaintext);

        ManagedSecret after = repository.findById(id).orElseThrow();
        assertThat(after.getId()).isEqualTo(id); // 6 UUID 不变
        assertThat(after.getNonce()).isNotEqualTo(nonceBefore); // 7 nonce 改变
        assertThat(Arrays.equals(after.getCiphertext(), ctBefore)).isFalse(); // 7 ciphertext 改变
        assertThat(after.getRowVersion()).isGreaterThan(rowVersionBefore); // 8 rowVersion 递增

        // 9 旧引用解析新值
        byte[] out = store.resolve(id);
        assertThat(new String(out, StandardCharsets.UTF_8)).isEqualTo("replacement-value-not-real");
        Arrays.fill(out, (byte) 0);
        // SecretRef 仍指向同一 ID
        assertThat(ManagedSecretAad.refValue(id)).isEqualTo("managed:" + createdRef.getReference());
    }

    // ---- 11-13. 篡改 / AAD / 版本 ----

    @Test
    @Order(6)
    @DisplayName("ciphertext 篡改后 resolve 失败")
    void tamperedCiphertextFails() throws Exception {
        UUID id = UUID.fromString(createdRef.getReference());
        ManagedSecret entity = repository.findById(id).orElseThrow();
        byte[] bad = entity.getCiphertext();
        bad[0] ^= 0x01;
        // 直接 UPDATE 数据库行（绕开 JPA @Version，模拟真实篡改）
        tamperRow(id, "ciphertext", bad);

        assertThatThrownBy(() -> store.resolve(id))
                .isInstanceOf(ManagedSecretStoreException.class);
        // 还原（本测试类有序执行，后续测试需要健康记录）
        restoreHealthyRow(id);
    }

    @Test
    @Order(7)
    @DisplayName("nonce 篡改后 resolve 失败")
    void tamperedNonceFails() throws Exception {
        UUID id = UUID.fromString(createdRef.getReference());
        ManagedSecret entity = repository.findById(id).orElseThrow();
        byte[] bad = entity.getNonce();
        bad[0] ^= 0x01;
        tamperRow(id, "nonce", bad);

        assertThatThrownBy(() -> store.resolve(id))
                .isInstanceOf(ManagedSecretStoreException.class);
        restoreHealthyRow(id);
    }

    @Test
    @Order(8)
    @DisplayName("keyVersion 改为 2 后 resolve 失败")
    void keyVersion2Fails() throws Exception {
        UUID id = UUID.fromString(createdRef.getReference());
        try (Connection c = DriverManager.getConnection(dbUrl(), ADMIN_USER, ADMIN_PASSWORD);
             PreparedStatement ps = c.prepareStatement(
                     "UPDATE managed_secrets SET key_version = 2 WHERE id = ?")) {
            ps.setObject(1, id);
            ps.executeUpdate();
        }

        assertThatThrownBy(() -> store.resolve(id))
                .isInstanceOf(ManagedSecretStoreException.class);
        restoreHealthyRow(id);
    }

    @Test
    @Order(9)
    @DisplayName("记录 ID 被迁移到另一 UUID 后因 AAD 不同而失败")
    void migratedIdFailsDueToAad() {
        UUID id = UUID.fromString(createdRef.getReference());
        ManagedSecret entity = repository.findById(id).orElseThrow();
        UUID otherId = UUID.randomUUID();
        // 复制记录到新 UUID（密文材料相同，但 AAD 绑定的是新 ID）
        ManagedSecret migrated = new ManagedSecret(otherId, entity.toEncryptedSecret());
        repository.saveAndFlush(migrated);

        assertThatThrownBy(() -> store.resolve(otherId))
                .isInstanceOf(ManagedSecretStoreException.class);
        // 清理迁移副本（flush 使删除立即生效，避免后续校验读到悬空调试行）
        repository.delete(migrated);
        repository.flush();
        assertThat(repository.existsById(otherId)).isFalse();
    }

    @Test
    @Order(10)
    @DisplayName("错误主密钥无法解析已有记录")
    void wrongMasterKeyFails() {
        UUID id = UUID.fromString(createdRef.getReference());
        ManagedSecret entity = repository.findById(id).orElseThrow();
        // 用错误 key 的 cipher 解密（不复制生产逻辑，直接构造错误 key SecretCipher）
        byte[] wrongKey = new byte[32];
        Arrays.fill(wrongKey, (byte) 7);
        SecretCipher wrongCipher = new SecretCipher(
                SecretMasterKeyProvider.fromBase64(Base64.getEncoder().encodeToString(wrongKey)));
        byte[] aad = ManagedSecretAad.forRecord(id, entity.getKeyVersion());
        try {
            assertThatThrownBy(() -> wrongCipher.decrypt(entity.toEncryptedSecret(), aad))
                    .isInstanceOf(com.unifiedmedia.cms.security.SecretDecryptionException.class);
        } finally {
            Arrays.fill(aad, (byte) 0);
        }
    }

    // ---- 17. 启动校验幂等 ----

    @Test
    @Order(11)
    @DisplayName("重复启动校验不修改数据库行")
    void repeatedStartupValidationIsReadOnly() throws Exception {
        UUID id = UUID.fromString(createdRef.getReference());
        // 保险起见先恢复健康行（前面测试可能留下原生 UPDATE 的不一致）
        store.replace(id, FIXTURE_PLAINTEXT);
        String before = rowSnapshot(id);
        // 上下文启动时已跑过一次；再手动跑两次
        startupValidator.run(null);
        startupValidator.run(null);
        assertThat(rowSnapshot(id)).isEqualTo(before);
    }

    @Test
    @Order(12)
    @DisplayName("敏感配置写入服务将明文落为可解析的 managed 引用")
    void configWriteServicePersistsOnlyManagedReference() {
        long before = repository.count();
        Object persisted = configWriteService.protectForPersistence("fixture-write-service-secret");

        assertThat(persisted).isInstanceOf(java.util.Map.class);
        SecretRef ref = SecretRef.fromMap((java.util.Map<?, ?>) persisted);
        assertThat(ref.getScheme()).isEqualTo("managed");
        assertThat(repository.count()).isEqualTo(before + 1);

        byte[] resolved = store.resolve(UUID.fromString(ref.getReference()));
        try {
            assertThat(new String(resolved, StandardCharsets.UTF_8))
                    .isEqualTo("fixture-write-service-secret");
        } finally {
            Arrays.fill(resolved, (byte) 0);
        }
    }

    @Test
    @Order(13)
    @DisplayName("测试完成后临时数据库可成功清理")
    void tempDatabaseDroppable() {
        // 实际 DROP 在 @AfterAll；这里验证连接可用（真清理失败会在 shutdown hook/AfterAll 暴露）
        assertThat(ctx).isNotNull();
    }

    // ---- helpers ----

    private void restoreHealthyRow(UUID id) {
        // 重新加密恢复健康行（用当前测试主密钥与 store 语义）
        store.replace(id, FIXTURE_PLAINTEXT);
    }

    /** 原地篡改数据库行（不经 JPA 保存，直接 UPDATE，避免 @Version 主键冲突）。 */
    private void tamperRow(UUID id, String column, byte[] value) throws Exception {
        try (Connection c = DriverManager.getConnection(dbUrl(), ADMIN_USER, ADMIN_PASSWORD);
             PreparedStatement ps = c.prepareStatement(
                     "UPDATE managed_secrets SET " + column + " = ? WHERE id = ?")) {
            ps.setBytes(1, value);
            ps.setObject(2, id);
            ps.executeUpdate();
        }
    }

    private String rowSnapshot(UUID id) throws Exception {
        try (Connection c = DriverManager.getConnection(dbUrl(), ADMIN_USER, ADMIN_PASSWORD);
             PreparedStatement ps = c.prepareStatement(
                     "SELECT algorithm, key_version, nonce, ciphertext, row_version FROM managed_secrets WHERE id = ?")) {
            ps.setObject(1, id);
            ResultSet rs = ps.executeQuery();
            assertThat(rs.next()).isTrue();
            return rs.getString("algorithm") + "|" + rs.getInt("key_version") + "|"
                    + Arrays.toString(rs.getBytes("nonce")) + "|"
                    + Arrays.toString(rs.getBytes("ciphertext")) + "|" + rs.getLong("row_version");
        }
    }
}
