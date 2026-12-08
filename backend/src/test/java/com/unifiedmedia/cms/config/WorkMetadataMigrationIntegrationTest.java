package com.unifiedmedia.cms.config;

import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import java.sql.DriverManager;
import java.util.UUID;
import static org.assertj.core.api.Assertions.*;

/** Upgrade evidence: only random databases owned by this test; no application files are touched. */
class WorkMetadataMigrationIntegrationTest {
    static final String ADMIN=System.getenv().getOrDefault("IT_ADMIN_URL","jdbc:postgresql://127.0.0.1:5432/postgres");
    static final String USER=System.getenv().getOrDefault("IT_ADMIN_USERNAME",System.getProperty("user.name"));
    static final String PASSWORD=System.getenv().getOrDefault("IT_ADMIN_PASSWORD","");
    static class Database implements AutoCloseable {
        final String name="work_metadata_it_"+UUID.randomUUID().toString().replace("-","").substring(0,10);
        final String url=ADMIN.substring(0,ADMIN.lastIndexOf('/')+1)+name;
        final JdbcTemplate jdbc;
        Database() throws Exception {
            try(var c=DriverManager.getConnection(ADMIN,USER,PASSWORD);var s=c.createStatement()){s.execute("CREATE DATABASE "+name);}
            jdbc=new JdbcTemplate(new DriverManagerDataSource(url,USER,PASSWORD));
            migrate("33");
        }
        void migrate(String target){Flyway.configure().dataSource(url,USER,PASSWORD).target(target).cleanDisabled(true).load().migrate();}
        public void close() throws Exception {
            try(var c=DriverManager.getConnection(ADMIN,USER,PASSWORD);var s=c.createStatement()){s.execute("DROP DATABASE "+name+" WITH (FORCE)");}
        }
    }
    @Test void identicalMetadataMovesToWorkOnceWithRelationsAndBodyFactsPreserved() throws Exception {
        try(var db=new Database()) {
            var jdbc=db.jdbc;UUID work=UUID.randomUUID(),node=UUID.randomUUID(),tag=UUID.randomUUID();
            jdbc.update("INSERT INTO assets(id,title,media_type) VALUES(?,'根记录旧投影','BOOK')",work);
            jdbc.update("INSERT INTO storage_nodes(id,name,provider_type,connection_config) VALUES(?,'隔离','LOCAL','{}')",node);
            UUID first=body(jdbc,work,node,"出版书名",11),second=body(jdbc,work,node,"出版书名",25);
            jdbc.update("INSERT INTO tags(id,name) VALUES(?,'共用标签')",tag);
            for(UUID id:java.util.List.of(first,second)) {
                jdbc.update("INSERT INTO version_tags VALUES(?,?)",id,tag);
                jdbc.update("INSERT INTO media_ratings(id,asset_id,content_version_id,source_platform,rating_value,max_value) VALUES(?,?,?,'source',9.2,10)",UUID.randomUUID(),work,id);
                jdbc.update("INSERT INTO media_reviews(id,asset_id,content_version_id,source_platform,author,content) VALUES(?,?,?,'source','作者','相同评论')",UUID.randomUUID(),work,id);
            }
            db.migrate("34");db.migrate("34");
            assertThat(jdbc.queryForObject("SELECT title FROM book_work_metadata WHERE asset_id=?",String.class,work)).isEqualTo("出版书名");
            assertThat(jdbc.queryForObject("SELECT count(*) FROM book_work_tags WHERE asset_id=?",Integer.class,work)).isEqualTo(1);
            assertThat(jdbc.queryForList("SELECT non_whitespace_char_count FROM asset_content_versions WHERE asset_id=? ORDER BY non_whitespace_char_count",Integer.class,work)).containsExactly(11,25);
            assertThat(jdbc.queryForObject("SELECT count(*) FROM media_ratings WHERE asset_id=? AND content_version_id IS NULL",Integer.class,work)).isEqualTo(1);
            assertThat(jdbc.queryForObject("SELECT count(*) FROM media_reviews WHERE asset_id=? AND content_version_id IS NULL",Integer.class,work)).isEqualTo(1);
            assertThat(jdbc.queryForObject("SELECT count(*) FROM book_metadata_migration_evidence WHERE asset_id=?",Integer.class,work)).isEqualTo(2);
            assertThat(jdbc.queryForObject("SELECT selected_content_version_id FROM assets WHERE id=?",UUID.class,work)).isIn(first,second);
            assertThatThrownBy(()->jdbc.update("UPDATE book_work_metadata SET authors='{}' WHERE asset_id=?",work)).isInstanceOf(org.springframework.dao.DataIntegrityViolationException.class);
            jdbc.update("UPDATE assets SET selected_content_version_id=? WHERE id=?",second,work);
            jdbc.update("DELETE FROM asset_content_versions WHERE id=?",first);
            assertThat(jdbc.queryForObject("SELECT count(*) FROM book_work_metadata WHERE asset_id=?",Integer.class,work)).isEqualTo(1);
            assertThat(jdbc.queryForObject("SELECT count(*) FROM media_ratings WHERE asset_id=?",Integer.class,work)).isEqualTo(1);
        }
    }
    @Test void conflictingLegacyBibliographyOrRelationsAbortWithoutFlatteningData() throws Exception {
        try(var db=new Database()) {
            var jdbc=db.jdbc;UUID work=UUID.randomUUID(),node=UUID.randomUUID();
            jdbc.update("INSERT INTO assets(id,title,media_type) VALUES(?,'冲突资料','BOOK')",work);
            jdbc.update("INSERT INTO storage_nodes(id,name,provider_type,connection_config) VALUES(?,'隔离','LOCAL','{}')",node);
            UUID first=body(jdbc,work,node,"出版社甲书名",11),second=body(jdbc,work,node,"出版社乙书名",25);
            assertThatThrownBy(()->db.migrate("34")).hasMessageContaining("旧作品内有不同版本资料");
            assertThat(jdbc.queryForList("SELECT title_override FROM asset_content_versions ORDER BY title_override",String.class)).containsExactly("出版社乙书名","出版社甲书名");
            assertThat(jdbc.queryForObject("SELECT count(*) FROM information_schema.tables WHERE table_name='book_work_metadata'",Integer.class)).isZero();
            jdbc.update("UPDATE asset_content_versions SET title_override='统一书名' WHERE asset_id=?",work);
            jdbc.update("INSERT INTO media_reviews(id,asset_id,content_version_id,source_platform,author,content) VALUES(?,?,?,'source','作者','只属于一份正文的旧资料')",UUID.randomUUID(),work,first);
            assertThatThrownBy(()->db.migrate("34")).hasMessageContaining("不同来源资料或分类");
            assertThat(jdbc.queryForObject("SELECT content FROM media_reviews WHERE content_version_id=?",String.class,first)).isEqualTo("只属于一份正文的旧资料");
            assertThat(jdbc.queryForObject("SELECT count(*) FROM asset_content_versions WHERE id IN (?,?)",Integer.class,first,second)).isEqualTo(2);
        }
    }
    @Test void metadataOnlyWorkKeepsContributorsIdentifiersAndPublicationData() throws Exception {
        try(var db=new Database()) {
            var jdbc=db.jdbc;UUID work=UUID.randomUUID(),creator=UUID.randomUUID();
            jdbc.update("INSERT INTO assets(id,title,summary,media_type) VALUES(?,'无正文作品','简介','BOOK')",work);
            jdbc.update("INSERT INTO creators(id,name) VALUES(?,'编者')",creator);
            jdbc.update("INSERT INTO asset_creators(id,asset_id,creator_id,role) VALUES(?,?,?,'EDITOR')",UUID.randomUUID(),work,creator);
            jdbc.update("INSERT INTO external_ids(id,asset_id,source,identifier,url,metadata) VALUES(?,?,'source','publication-id','https://example.com/book','{}')",UUID.randomUUID(),work);
            jdbc.update("INSERT INTO book_details(id,asset_id,publisher,language,extra_data) VALUES(?,?,'出版社','zh','{\"isbn\":\"fixture-isbn\"}')",UUID.randomUUID(),work);
            db.migrate("34");
            var data=jdbc.queryForMap("SELECT * FROM book_work_metadata WHERE asset_id=?",work);
            assertThat(data).containsEntry("title","无正文作品").containsEntry("publisher","出版社").containsEntry("isbn","fixture-isbn");
            assertThat(data.get("contributors").toString()).contains("编者","EDITOR");
            assertThat(data.get("external_identifiers").toString()).contains("publication-id");
            assertThat(jdbc.queryForObject("SELECT count(*) FROM asset_content_versions WHERE asset_id=?",Integer.class,work)).isZero();
        }
    }
    @Test void coverRefreshMigrationCoalescesByWorkWithoutDiscardingPendingEdits() throws Exception {
        try(var db=new Database()) {
            var jdbc=db.jdbc;UUID work=UUID.randomUUID(),node=UUID.randomUUID();
            jdbc.update("INSERT INTO assets(id,title,media_type) VALUES(?,'封面归属迁移','BOOK')",work);
            jdbc.update("INSERT INTO storage_nodes(id,name,provider_type,connection_config) VALUES(?,'隔离','LOCAL','{}')",node);
            UUID first=body(jdbc,work,node,"相同书名",11),second=body(jdbc,work,node,"相同书名",25);
            db.migrate("36");
            jdbc.update("INSERT INTO book_cover_refresh(version_id,requested,handled,run_generation,updated_at) VALUES(?,5,2,4,'2026-10-01')",first);
            jdbc.update("INSERT INTO book_cover_refresh(version_id,requested,handled,run_generation,failure_code,updated_at) VALUES(?,3,1,2,'AUTOMATION_LOCKED','2026-10-02')",second);
            db.migrate("37");db.migrate("37");
            assertThat(jdbc.queryForMap("SELECT requested,handled,run_generation,failure_code FROM book_cover_refresh WHERE asset_id=?",work))
                    .containsEntry("requested",8L).containsEntry("handled",3L).containsEntry("run_generation",4L).containsEntry("failure_code","AUTOMATION_LOCKED");
            assertThat(jdbc.queryForObject("SELECT count(*) FROM asset_content_versions WHERE asset_id=?",Integer.class,work)).isEqualTo(2);
            jdbc.update("UPDATE assets SET selected_content_version_id=NULL WHERE id=?",work);
            jdbc.update("DELETE FROM asset_content_versions WHERE asset_id=?",work);
            assertThat(jdbc.queryForObject("SELECT count(*) FROM book_cover_refresh WHERE asset_id=?",Integer.class,work)).isEqualTo(1);
            jdbc.update("DELETE FROM assets WHERE id=?",work);
            assertThat(jdbc.queryForObject("SELECT count(*) FROM book_cover_refresh WHERE asset_id=?",Integer.class,work)).isZero();
        }
    }

    static UUID body(JdbcTemplate jdbc,UUID owner,UUID node,String title,int characters) {
        UUID file=UUID.randomUUID(),id=UUID.randomUUID();
        jdbc.update("INSERT INTO asset_files(id,asset_id,storage_node_id,media_category,media_format,mime_type,remote_path,file_name,media_details) VALUES(?,?,?,'BOOK','TXT','text/plain',?,'fixture.txt','{}')",file,owner,node,"/fixture/"+file);
        jdbc.update("""
            INSERT INTO asset_content_versions(id,asset_id,document_file_id,created_at,content_hash,logical_name,source_format,
            charset_name,line_count,non_whitespace_char_count,chapter_catalog,title_override,summary_override,authors,registration_hash,registration_identity)
            VALUES(?,?,?,CURRENT_TIMESTAMP,?,'fixture.txt','TXT','UTF-8',1,?,'{}',?,'统一简介','["作者"]',?,'{}')
            """,id,owner,file,"a".repeat(64),characters,title,id.toString().replace("-","").repeat(2));
        return id;
    }
}
