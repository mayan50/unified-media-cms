package com.unifiedmedia.cms.pipeline.storage;

import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.*;
import java.sql.*;
import java.util.*;
import static org.assertj.core.api.Assertions.*;

/** Each case owns a random real PostgreSQL database; never migrates a user database. */
class IndependentStoragePathsMigrationTest {
    static final String ADMIN=env("IT_ADMIN_URL","jdbc:postgresql://localhost:5432/postgres");
    static final String USER=env("IT_ADMIN_USERNAME",System.getProperty("user.name"));
    static final String PASSWORD=env("IT_ADMIN_PASSWORD","");
    String db,url;
    UUID node=UUID.randomUUID(),asset=UUID.randomUUID(),file=UUID.randomUUID();
    Thread hook;
    @BeforeEach void setup() throws Exception {
        db="storage_path_it_"+UUID.randomUUID().toString().replace("-","").substring(0,10);
        url=ADMIN.substring(0,ADMIN.lastIndexOf('/')+1)+db;
        try(Connection c=DriverManager.getConnection(ADMIN,USER,PASSWORD); Statement st=c.createStatement()) {
            st.execute("CREATE DATABASE "+db);
        }
        hook=new Thread(this::drop); Runtime.getRuntime().addShutdownHook(hook);
        flyway("8").migrate();
        exec("INSERT INTO assets(id,media_type,title) VALUES(?,'BOOK','fixture')",asset);
    }
    @AfterEach void cleanup() { drop(); Runtime.getRuntime().removeShutdownHook(hook); }
    void drop() {
        if(db==null)return;
        try(Connection c=DriverManager.getConnection(ADMIN,USER,PASSWORD);Statement st=c.createStatement()) {
            st.execute("DROP DATABASE IF EXISTS "+db+" WITH (FORCE)");
        } catch(Exception e) { throw new IllegalStateException("Test database cleanup failed",e); }
    }
    Flyway flyway(String target) {
        return Flyway.configure().dataSource(url,USER,PASSWORD).locations("classpath:db/migration")
                .target(target).cleanDisabled(true).load();
    }
    void seed(String provider,String root,String path) throws Exception {
        exec("INSERT INTO storage_nodes(id,name,provider_type,base_path,connection_config,is_readonly,is_maintaining) VALUES(?,'fixture',?,?,'{}',false,false)",node,provider,root);
        exec("INSERT INTO asset_files(id,asset_id,storage_node_id,remote_path,file_name,media_category,media_format,mime_type,media_details) VALUES(?,?,?,?,'a.txt','BOOK','TXT','text/plain','{}')",file,asset,node,path);
        exec("INSERT INTO storage_routings(id,primary_node_id,media_category,attachment_role,path_template,priority) VALUES(?,?,'ALL','ALL','{{material.fileName}}',0)",UUID.randomUUID(),node);
    }
    @Test void localRelativeRowsBecomeAbsoluteWithoutChangingConnectionOrRecords() throws Exception {
        seed("LOCAL","/old-library","books/a.txt");
        flyway("9").migrate();
        assertThat(value("SELECT remote_path FROM asset_files")).isEqualTo("/old-library/books/a.txt");
        assertThat(value("SELECT output_directory FROM storage_routings")).isEqualTo("/old-library");
        assertThat(value("SELECT count(*)::text FROM asset_files")).isEqualTo("1");
        assertThat(value("SELECT count(*)::text FROM information_schema.columns WHERE table_name='storage_nodes' AND column_name='base_path'")).isEqualTo("0");
        assertThat(flyway("9").migrate().migrationsExecuted).isZero();
    }
    @Test void localAlreadyAbsoluteFileNeverChangesWithOldRoot() throws Exception {
        seed("LOCAL","/old-library","/independent/a.txt");
        flyway("9").migrate();
        assertThat(value("SELECT remote_path FROM asset_files")).isEqualTo("/independent/a.txt");
    }
    @Test void webdavPreservesServiceRelativeFileAndOutputDirectory() throws Exception {
        seed("WEBDAV","books","a.txt");
        exec("INSERT INTO asset_attachments(id,asset_id,storage_node_id,relative_path,file_name,attachment_role,is_primary) VALUES(?,?,?,'covers/a.png','a.png','COVER',true)",UUID.randomUUID(),asset,node);
        flyway("9").migrate();
        assertThat(value("SELECT remote_path FROM asset_files")).isEqualTo("/books/a.txt");
        assertThat(value("SELECT output_directory FROM storage_routings")).isEqualTo("/books");
        assertThat(value("SELECT relative_path FROM asset_attachments")).isEqualTo("/books/covers/a.png");
        assertThat(value("SELECT cover_url FROM assets")).isEqualTo("webdav://"+node+"//books/covers/a.png");
    }
    @Test void ambiguousS3PrefixFailsAndRollsBackEverything() throws Exception {
        seed("S3","books","books/a.txt");
        assertThatThrownBy(()->flyway("9").migrate()).hasStackTraceContaining("前缀歧义");
        assertThat(value("SELECT base_path FROM storage_nodes")).isEqualTo("books");
        assertThat(value("SELECT remote_path FROM asset_files")).isEqualTo("books/a.txt");
        assertThat(value("SELECT count(*)::text FROM information_schema.columns WHERE table_name='storage_routings' AND column_name='output_directory'")).isEqualTo("0");
    }
    @Test void rootlessOldLocalRelativeFileFailsWithoutGuessingCurrentDirectory() throws Exception {
        seed("LOCAL","","a.txt");
        assertThatThrownBy(()->flyway("9").migrate()).hasStackTraceContaining("明确本地位置");
        assertThat(value("SELECT remote_path FROM asset_files")).isEqualTo("a.txt");
    }
    @Test void oldWorkflowStopsMigrationWithoutDeletingOrRewritingIt() throws Exception {
        seed("LOCAL","/old-library","a.txt");
        exec("INSERT INTO templates(id,name,graph_definition) VALUES(?,'fixture','{}')",UUID.randomUUID());
        assertThatThrownBy(()->flyway("9").migrate()).hasStackTraceContaining("旧工作流");
        assertThat(value("SELECT count(*)::text FROM templates")).isEqualTo("1");
        assertThat(value("SELECT base_path FROM storage_nodes")).isEqualTo("/old-library");
    }
    @Test void productionConnectionReferenceQueryCoversRoutesAndFrozenProductConfiguration() throws Exception {
        seed("LOCAL","/old-library","a.txt");
        // The production reference query covers resources introduced after V9 too.
        flyway("latest").migrate();
        assertThat(hasReferences()).isTrue();
        exec("DELETE FROM asset_files"); exec("DELETE FROM storage_routings");
        assertThat(hasReferences()).isFalse();
        exec("INSERT INTO pipeline_jobs(id,name,book_request,status) VALUES(?,'fixture',?::jsonb,'PENDING')", UUID.randomUUID(),
                "{\"paths\":{\"storage_node_id\":\""+node+"\",\"path\":\"/work\"}}");
        assertThat(hasReferences()).isTrue();
        exec("DELETE FROM pipeline_jobs");
        assertThat(hasReferences()).isFalse();
        exec("INSERT INTO pipeline_jobs(id,name,graph_definition,input_storage_node_id,status) VALUES(?,'fixture','{}',?,'PENDING')",UUID.randomUUID(),node);
        assertThat(hasReferences()).isTrue();
    }
    boolean hasReferences() throws Exception {
        String sql = com.unifiedmedia.cms.repository.StorageNodeRepository.class.getMethod("hasResourceReferences", UUID.class)
                .getAnnotation(org.springframework.data.jpa.repository.Query.class).value().replace(":id", "?");
        try(Connection c=DriverManager.getConnection(url,USER,PASSWORD); PreparedStatement p=c.prepareStatement(sql)) {
            for(int i=1;i<=p.getParameterMetaData().getParameterCount();i++)p.setObject(i,node);
            try(ResultSet r=p.executeQuery()) { r.next(); return r.getBoolean(1); }
        }
    }
    void exec(String sql,Object... args) throws Exception {
        try(Connection c=DriverManager.getConnection(url,USER,PASSWORD);PreparedStatement p=c.prepareStatement(sql)) {
            for(int i=0;i<args.length;i++)p.setObject(i+1,args[i]); p.executeUpdate();
        }
    }
    String value(String sql)throws Exception {
        try(Connection c=DriverManager.getConnection(url,USER,PASSWORD);Statement s=c.createStatement();ResultSet r=s.executeQuery(sql)) {
            assertThat(r.next()).isTrue();return r.getString(1);
        }
    }
    static String env(String name,String fallback) {
        String v=System.getenv(name);return v==null||v.isBlank()?fallback:v;
    }
}
