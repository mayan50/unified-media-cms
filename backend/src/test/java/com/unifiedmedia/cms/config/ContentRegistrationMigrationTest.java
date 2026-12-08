package com.unifiedmedia.cms.config;

import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import java.sql.DriverManager;
import java.util.UUID;
import static org.assertj.core.api.Assertions.*;

/** Upgrade only an owned disposable V15 database; no guessed registration backfill. */
class ContentRegistrationMigrationTest {
    @Test void keepsExistingRowsAndSeparatesRegistrationFromBodyIdentity() throws Exception {
        String user=System.getenv().getOrDefault("IT_ADMIN_USERNAME",System.getProperty("user.name"));
        String password=System.getenv().getOrDefault("IT_ADMIN_PASSWORD","");
        String db="content_registration_it_"+UUID.randomUUID().toString().replace("-","").substring(0,10);
        String admin=System.getenv().getOrDefault("IT_ADMIN_URL","jdbc:postgresql://localhost:5432/postgres");
        String url=admin.substring(0,admin.lastIndexOf('/')+1)+db;
        try(var c=DriverManager.getConnection(admin,user,password);var s=c.createStatement()){s.execute("CREATE DATABASE "+db);}
        Thread hook=new Thread(()->drop(admin,user,password,db));Runtime.getRuntime().addShutdownHook(hook);
        try {
            flyway(url,user,password,"15").migrate();
            var jdbc=new JdbcTemplate(new DriverManagerDataSource(url,user,password));
            UUID node=UUID.randomUUID(),asset=UUID.randomUUID(),file=UUID.randomUUID(),old=UUID.randomUUID();
            jdbc.update("INSERT INTO storage_nodes(id,name,provider_type,connection_config) VALUES(?,'fixture','LOCAL','{}')",node);
            jdbc.update("INSERT INTO assets(id,title,media_type) VALUES(?,'fixture','BOOK')",asset);
            jdbc.update("INSERT INTO asset_files(id,asset_id,storage_node_id,remote_path,file_name,media_category,media_format,mime_type,media_details) VALUES(?,?,?,'/fixture','fixture.txt','BOOK','TXT','text/plain','{}')",file,asset,node);
            jdbc.update("""
                    INSERT INTO asset_content_versions(id,asset_id,created_at,document_file_id,content_hash,logical_name,source_format,charset_name,line_count,non_whitespace_char_count,chapter_catalog,publisher)
                    VALUES(?,?,now(),?,?,'fixture.txt','TXT','UTF-8',1,1,'{}','existing fixture publisher')
                    """,old,asset,file,"a".repeat(64));
            var upgrade=flyway(url,user,password,"16");assertThat(upgrade.migrate().migrationsExecuted).isEqualTo(1);
            assertThat(jdbc.queryForObject("SELECT publisher FROM asset_content_versions WHERE id=?",String.class,old)).isEqualTo("existing fixture publisher");
            assertThat(jdbc.queryForObject("SELECT registration_hash FROM asset_content_versions WHERE id=?",String.class,old)).isNull();
            UUID added=UUID.randomUUID();
            jdbc.update("""
                    INSERT INTO asset_content_versions(id,asset_id,created_at,document_file_id,content_hash,logical_name,source_format,charset_name,line_count,non_whitespace_char_count,chapter_catalog,registration_hash,registration_identity)
                    VALUES(?,?,now(),?,?,'fixture.txt','TXT','UTF-8',1,1,'{}',?,'{}')
                    """,added,asset,file,"a".repeat(64),"b".repeat(64));
            assertThat(jdbc.queryForObject("SELECT count(*) FROM asset_content_versions WHERE asset_id=?",Integer.class,asset)).isEqualTo(2);
            assertThatThrownBy(()->jdbc.update("UPDATE asset_content_versions SET registration_hash=?,registration_identity='{}' WHERE id=?","b".repeat(64),old))
                    .isInstanceOf(org.springframework.dao.DataIntegrityViolationException.class);
            assertThat(upgrade.migrate().migrationsExecuted).isZero();
        } finally {drop(admin,user,password,db);Runtime.getRuntime().removeShutdownHook(hook);}
    }
    private static Flyway flyway(String url,String user,String password,String version){return Flyway.configure().dataSource(url,user,password).locations("classpath:db/migration").target(version).cleanDisabled(true).load();}
    private static void drop(String admin,String user,String password,String db){
        try(var c=DriverManager.getConnection(admin,user,password);var s=c.createStatement()){s.execute("DROP DATABASE IF EXISTS "+db+" WITH (FORCE)");}
        catch(Exception e){throw new IllegalStateException("Owned registration test database cleanup failed",e);}
    }
}
