package com.unifiedmedia.cms.security;

import com.unifiedmedia.cms.UnifiedMediaCmsApplication;
import com.unifiedmedia.cms.entity.Asset;
import com.unifiedmedia.cms.repository.AssetRepository;
import com.unifiedmedia.cms.security.store.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.jdbc.core.JdbcTemplate;
import java.nio.file.*;
import java.nio.file.attribute.PosixFilePermissions;
import java.sql.DriverManager;
import java.util.*;
import static org.assertj.core.api.Assertions.*;

/** Actual application restarts + isolated PG and HTTP. Never touches a user DB/key/file. */
class CredentialDegradedStartupIntegrationTest {
    @TempDir Path root;
    final String admin=System.getenv().getOrDefault("IT_ADMIN_URL","jdbc:postgresql://localhost:5432/postgres");
    final String user=System.getenv().getOrDefault("IT_ADMIN_USERNAME",System.getProperty("user.name"));
    final String password=System.getenv().getOrDefault("IT_ADMIN_PASSWORD","");
    final String database="credential_restart_it_"+UUID.randomUUID().toString().replace("-","").substring(0,10);
    ConfigurableApplicationContext start() {
        return new SpringApplicationBuilder(UnifiedMediaCmsApplication.class).run(
                "--spring.datasource.url="+admin.substring(0,admin.lastIndexOf('/')+1)+database,
                "--spring.datasource.username="+user,"--spring.datasource.password="+password,
                "--server.address=127.0.0.1","--server.port=0","--spring.config.import=",
                "--cms.security.secrets.master-key=","--cms.security.secrets.key-file="+root.resolve("secrets/master.key"),
                "--cms.plugin.dir="+root.resolve("plugins"),"--cms.content.root="+root.resolve("content"),
                "--cms.resources.temporary-root="+root.resolve("resources"),"--cms.metadata-cache.redis-host=",
                "--cms.organizer.automation-enabled=false","--cms.conversions.refresh.enabled=false","--cms.covers.refresh.enabled=false");
    }
    String get(ConfigurableApplicationContext context,String path) throws Exception {
        int port=((org.springframework.boot.web.context.WebServerApplicationContext)context).getWebServer().getPort();
        var response=java.net.http.HttpClient.newHttpClient().send(java.net.http.HttpRequest.newBuilder(
                java.net.URI.create("http://127.0.0.1:"+port+path)).GET().build(),java.net.http.HttpResponse.BodyHandlers.ofString());
        assertThat(response.statusCode()).isEqualTo(200);return response.body();
    }
    @Test void lostAndWrongKeyKeepHttpLibraryAndSettingsAliveWithoutMutatingCredentialsThenOriginalKeyRestoresThem() throws Exception {
        try(var connection=DriverManager.getConnection(admin,user,password);var sql=connection.createStatement()) {sql.execute("CREATE DATABASE "+database);}
        var keyFile=root.resolve("secrets/master.key");UUID secretId;byte[] backup;String encryptedBefore;UUID bookId;
        try {
            try(var app=start()) {
                assertThat(Files.exists(keyFile)).isTrue();backup=Files.readAllBytes(keyFile);
                assertThat(Files.getPosixFilePermissions(keyFile)).isEqualTo(PosixFilePermissions.fromString("rw-------"));
                var store=app.getBean(ManagedSecretStore.class);
                secretId=UUID.fromString(store.create("fixture-secret-not-a-real-credential".getBytes()).getReference());
                app.getBean(com.unifiedmedia.cms.repository.AppSettingRepository.class).saveAndFlush(
                        com.unifiedmedia.cms.entity.AppSetting.builder().settingKey("plugin.node.credential-restart-fixture.secrets")
                                .settingValue("{\"cookie\":{\"$secretRef\":\"managed:"+secretId+"\"}}").build());
                bookId=app.getBean(AssetRepository.class).saveAndFlush(Asset.builder().title("凭据丢失仍可查看的书").mediaType("BOOK").build()).getId();
                encryptedBefore=app.getBean(JdbcTemplate.class).queryForObject("SELECT encode(ciphertext,'hex')||encode(nonce,'hex') FROM managed_secrets WHERE id=?",String.class,secretId);
                assertThat(get(app,"/api/settings/credentials/status")).contains("\"available\":true").doesNotContain("fixture-secret");
            }
            Files.delete(keyFile);
            try(var app=start()) {
                assertThat(Files.exists(keyFile)).isFalse();
                assertThat(get(app,"/api/settings/credentials/status")).contains("\"available\":false","KEY_UNAVAILABLE");
                assertThat(get(app,"/api/assets/summaries")).contains("凭据丢失仍可查看的书");
                get(app,"/api/products/novel-organizer/default-policy");get(app,"/api/internet-metadata/settings");
                var store=app.getBean(ManagedSecretStore.class);
                assertThatThrownBy(()->store.resolve(secretId)).isInstanceOf(ManagedSecretStoreException.class);
                assertThatThrownBy(()->store.create("must-not-be-written".getBytes())).isInstanceOf(ManagedSecretStoreException.class);
                assertThat(app.getBean(JdbcTemplate.class).queryForObject("SELECT encode(ciphertext,'hex')||encode(nonce,'hex') FROM managed_secrets WHERE id=?",String.class,secretId)).isEqualTo(encryptedBefore);
            }
            byte[] wrong=new byte[32];Arrays.fill(wrong,(byte)7);Files.write(keyFile,Base64.getEncoder().encode(wrong));
            Files.setPosixFilePermissions(keyFile,PosixFilePermissions.fromString("rw-------"));
            try(var app=start()) {
                assertThat(get(app,"/api/settings/credentials/status")).contains("\"available\":false","CREDENTIALS_UNREADABLE");
                get(app,"/api/assets/summaries");get(app,"/api/products/novel-organizer/default-policy");
                assertThatThrownBy(()->app.getBean(ManagedSecretStore.class).create("must-not-be-written".getBytes())).isInstanceOf(ManagedSecretStoreException.class);
                assertThat(app.getBean(AssetRepository.class).existsById(bookId)).isTrue();
                assertThat(app.getBean(JdbcTemplate.class).queryForObject("SELECT count(*) FROM managed_secrets",Long.class)).isEqualTo(1);
            }
            Files.write(keyFile,backup);
            try(var app=start()) {
                assertThat(get(app,"/api/settings/credentials/status")).contains("\"available\":true");
                byte[] restored=app.getBean(ManagedSecretStore.class).resolve(secretId);
                assertThat(new String(restored,java.nio.charset.StandardCharsets.UTF_8)).isEqualTo("fixture-secret-not-a-real-credential");Arrays.fill(restored,(byte)0);
                assertThat(Files.readAllBytes(keyFile)).isEqualTo(backup);Arrays.fill(backup,(byte)0);
                assertThat(app.getBean(JdbcTemplate.class).queryForObject("SELECT encode(ciphertext,'hex')||encode(nonce,'hex') FROM managed_secrets WHERE id=?",String.class,secretId)).isEqualTo(encryptedBefore);
            }
        } finally {
            try(var connection=DriverManager.getConnection(admin,user,password);var sql=connection.createStatement()) {sql.execute("DROP DATABASE "+database+" WITH (FORCE)");}
        }
    }
}
