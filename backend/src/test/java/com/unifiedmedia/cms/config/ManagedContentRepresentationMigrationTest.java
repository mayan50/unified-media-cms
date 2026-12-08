package com.unifiedmedia.cms.config;

import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import java.sql.DriverManager;
import java.util.UUID;
import static org.assertj.core.api.Assertions.*;

class ManagedContentRepresentationMigrationTest {
    @Test void v19PreservesExistingBytesAndLogicalIdentityAndConstrainsHealth() throws Exception {
        String admin=System.getenv().getOrDefault("IT_ADMIN_URL","jdbc:postgresql://localhost:5432/postgres");
        String user=System.getenv().getOrDefault("IT_ADMIN_USERNAME",System.getProperty("user.name"));
        String password=System.getenv().getOrDefault("IT_ADMIN_PASSWORD","");
        String database="content_representation_it_"+UUID.randomUUID().toString().replace("-","").substring(0,10);
        String url=admin.substring(0,admin.lastIndexOf('/')+1)+database;
        try(var connection=DriverManager.getConnection(admin,user,password);var sql=connection.createStatement()) {
            sql.execute("CREATE DATABASE "+database);
        }
        Thread hook=new Thread(()->drop(admin,user,password,database));Runtime.getRuntime().addShutdownHook(hook);
        try {
            Flyway.configure().dataSource(url,user,password).locations("classpath:db/migration").target("18").load().migrate();
            var jdbc=new JdbcTemplate(new DriverManagerDataSource(url,user,password));
            UUID node=UUID.randomUUID(),asset=UUID.randomUUID(),file=UUID.randomUUID(),version=UUID.randomUUID();
            jdbc.update("INSERT INTO storage_nodes(id,name,provider_type,connection_config) VALUES(?,'fixture','LOCAL','{}')",node);
            jdbc.update("INSERT INTO assets(id,title,media_type) VALUES(?,'fixture','BOOK')",asset);
            jdbc.update("""
                    INSERT INTO asset_files(id,asset_id,storage_node_id,remote_path,file_name,file_size,
                        media_category,media_format,mime_type,media_details,publication_purpose,content_hash)
                    VALUES(?,?,?,'/fixture/body.txt','body.txt',123,'BOOK','TXT','text/plain','{}','BOOK_DOCUMENT',?)
                    """,file,asset,node,"a".repeat(64));
            jdbc.update("""
                    INSERT INTO asset_content_versions(id,asset_id,created_at,document_file_id,content_hash,logical_name,
                        source_format,charset_name,line_count,non_whitespace_char_count,chapter_catalog,title_override)
                    VALUES(?,?,now(),?,?,'body.txt','TXT','UTF-8',1,1,'{}','manual fixture')
                    """,version,asset,file,"a".repeat(64));
            var flyway=Flyway.configure().dataSource(url,user,password).locations("classpath:db/migration").target("19").load();
            assertThat(flyway.migrate().migrationsExecuted).isEqualTo(1);
            assertThat(jdbc.queryForObject("SELECT content_encoding FROM asset_files WHERE id=?",String.class,file)).isEqualTo("IDENTITY");
            assertThat(jdbc.queryForObject("SELECT logical_size FROM asset_files WHERE id=?",Long.class,file)).isEqualTo(123L);
            assertThat(jdbc.queryForObject("SELECT content_hash FROM asset_files WHERE id=?",String.class,file)).isEqualTo("a".repeat(64));
            assertThat(jdbc.queryForObject("SELECT title_override FROM asset_content_versions WHERE id=?",String.class,version)).isEqualTo("manual fixture");
            assertThat(jdbc.queryForObject("SELECT resource_state FROM asset_files WHERE id=?",String.class,file)).isEqualTo("UNKNOWN");
            assertThatThrownBy(()->jdbc.update("UPDATE asset_files SET content_encoding='unsupported' WHERE id=?",file))
                    .isInstanceOf(org.springframework.dao.DataIntegrityViolationException.class);
            assertThatThrownBy(()->jdbc.update("UPDATE asset_files SET resource_state='invented' WHERE id=?",file))
                    .isInstanceOf(org.springframework.dao.DataIntegrityViolationException.class);
            assertThat(flyway.migrate().migrationsExecuted).isZero();
        } finally { drop(admin,user,password,database);Runtime.getRuntime().removeShutdownHook(hook); }
    }

    static void drop(String admin,String user,String password,String database) {
        try(var connection=DriverManager.getConnection(admin,user,password);var sql=connection.createStatement()) {
            sql.execute("DROP DATABASE IF EXISTS "+database+" WITH (FORCE)");
        } catch (Exception failure) { throw new IllegalStateException("隔离测试库清理失败"); }
    }
}
