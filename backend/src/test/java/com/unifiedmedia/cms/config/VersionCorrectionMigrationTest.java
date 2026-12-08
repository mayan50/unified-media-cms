package com.unifiedmedia.cms.config;

import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import java.sql.DriverManager;
import java.util.UUID;
import static org.assertj.core.api.Assertions.*;

/** Upgrade an owned V19 database with real rows; do not alter existing content. */
class VersionCorrectionMigrationTest {
    @Test void upgradeRetainsRowsAndOwnershipConstraintsWhileAllowingRetainedSiblingRegistrations() throws Exception {
        String user=System.getenv().getOrDefault("IT_ADMIN_USERNAME",System.getProperty("user.name"));
        String password=System.getenv().getOrDefault("IT_ADMIN_PASSWORD","");
        String admin=System.getenv().getOrDefault("IT_ADMIN_URL","jdbc:postgresql://localhost:5432/postgres");
        String db="version_correction_it_"+UUID.randomUUID().toString().replace("-","").substring(0,10);
        String url=admin.substring(0,admin.lastIndexOf('/')+1)+db;
        try(var c=DriverManager.getConnection(admin,user,password);var s=c.createStatement()){s.execute("CREATE DATABASE "+db);}
        Thread hook=new Thread(()->drop(admin,user,password,db));Runtime.getRuntime().addShutdownHook(hook);
        try {
            Flyway.configure().dataSource(url,user,password).locations("classpath:db/migration").target("19").load().migrate();
            var jdbc=new JdbcTemplate(new DriverManagerDataSource(url,user,password));
            UUID node=UUID.randomUUID(),asset=UUID.randomUUID(),file=UUID.randomUUID(),version=UUID.randomUUID();
            jdbc.update("INSERT INTO storage_nodes(id,name,provider_type,connection_config) VALUES(?,'fixture','LOCAL','{}')",node);
            jdbc.update("INSERT INTO assets(id,title,media_type) VALUES(?,'fixture','BOOK')",asset);
            jdbc.update("INSERT INTO asset_files(id,asset_id,storage_node_id,remote_path,file_name,media_category,media_format,mime_type,media_details) VALUES(?,?,?,'/fixture','fixture.txt','BOOK','TXT','text/plain','{}')",file,asset,node);
            jdbc.update("""
                    INSERT INTO asset_content_versions(id,asset_id,created_at,document_file_id,content_hash,logical_name,
                    source_format,charset_name,line_count,non_whitespace_char_count,chapter_catalog,registration_hash,registration_identity)
                    VALUES(?,?,now(),?,?,'fixture.txt','TXT','UTF-8',1,1,'{}',?,'{"fixture":"immutable"}')
                    """,version,asset,file,"a".repeat(64),"b".repeat(64));
            var before=jdbc.queryForMap("SELECT * FROM asset_content_versions WHERE id=?",version);
            var latest=Flyway.configure().dataSource(url,user,password).locations("classpath:db/migration").target("20").load();
            assertThat(latest.migrate().migrationsExecuted).isEqualTo(1);
            assertThat(jdbc.queryForMap("SELECT * FROM asset_content_versions WHERE id=?",version)).isEqualTo(before);
            assertThat(jdbc.queryForObject("SELECT count(*) FROM pg_constraint WHERE conname IN ('fk_task_content_owner','asset_source_bindings_content_version_id_asset_id_fkey') AND condeferrable AND condeferred",Integer.class)).isEqualTo(2);
            assertThat(jdbc.queryForObject("SELECT indisunique FROM pg_index WHERE indexrelid='ix_content_registration'::regclass",Boolean.class)).isFalse();
            assertThat(jdbc.queryForObject("SELECT count(*) FROM pg_constraint WHERE conname IN ('fk_content_document_owner','fk_file_content_owner','fk_selected_content_owner')",Integer.class)).isEqualTo(3);
            assertThat(latest.migrate().migrationsExecuted).isZero();
        } finally { drop(admin,user,password,db);Runtime.getRuntime().removeShutdownHook(hook); }
    }
    static void drop(String admin,String user,String password,String db) {
        try(var c=DriverManager.getConnection(admin,user,password);var s=c.createStatement()){s.execute("DROP DATABASE IF EXISTS "+db+" WITH (FORCE)");}
        catch(Exception failure){throw new IllegalStateException("隔离测试库清理失败");}
    }
}
