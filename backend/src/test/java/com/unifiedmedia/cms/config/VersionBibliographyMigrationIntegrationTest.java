package com.unifiedmedia.cms.config;

import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import java.sql.DriverManager;
import java.util.UUID;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** Real V20 through V28 upgrades, limited to the random database created by this test. */
class VersionBibliographyMigrationIntegrationTest {
    private static final String ADMIN=System.getenv().getOrDefault("IT_ADMIN_URL","jdbc:postgresql://localhost:5432/postgres");
    private static final String USER=System.getenv().getOrDefault("IT_ADMIN_USERNAME",System.getProperty("user.name"));
    private static final String PASSWORD=System.getenv().getOrDefault("IT_ADMIN_PASSWORD","");

    @Test void freezesEffectiveValuesPreservesOverridesAndDoesNotFollowFutureWorkEdits() throws Exception {
        String database="version_bibliography_it_"+UUID.randomUUID().toString().replace("-","").substring(0,10);
        String url=ADMIN.substring(0,ADMIN.lastIndexOf('/')+1)+database;
        try(var c=DriverManager.getConnection(ADMIN,USER,PASSWORD);var s=c.createStatement()) {
            s.execute("CREATE DATABASE "+database);
        }
        Thread hook=new Thread(()->drop(database));Runtime.getRuntime().addShutdownHook(hook);
        try {
            Flyway.configure().dataSource(url,USER,PASSWORD).target("20").cleanDisabled(true).load().migrate();
            var jdbc=new JdbcTemplate(new DriverManagerDataSource(url,USER,PASSWORD));
            UUID owner=UUID.randomUUID(),node=UUID.randomUUID(),creator=UUID.randomUUID();
            jdbc.update("INSERT INTO assets(id,title,summary,original_title,tagline,publish_year,media_type) VALUES(?,?,?,?,?,?,'BOOK')",
                    owner,"原公共名称","原公共简介","Original","标语",2024);
            jdbc.update("INSERT INTO book_details(id,asset_id,publisher,language,published_date,pages,extra_data) VALUES(?,?,?,'zh','2024-01-02',100,'{\"translator\":\"旧译者\",\"isbn\":\"fixture-isbn\"}')",
                    UUID.randomUUID(),owner,"旧出版社");
            jdbc.update("INSERT INTO creators(id,name) VALUES(?,?)",creator,"旧作者");
            jdbc.update("INSERT INTO asset_creators(id,asset_id,creator_id,role) VALUES(?,?,?,'AUTHOR')",UUID.randomUUID(),owner,creator);
            jdbc.update("INSERT INTO storage_nodes(id,name,provider_type,connection_config) VALUES(?,'fixture','LOCAL','{}')",node);
            UUID first=insertVersion(jdbc,owner,node,null,null),second=insertVersion(jdbc,owner,node,"独立名称","");
            var flyway=Flyway.configure().dataSource(url,USER,PASSWORD).target("21").cleanDisabled(true).load();
            assertThat(flyway.migrate().migrationsExecuted).isEqualTo(1);
            assertThat(jdbc.queryForObject("SELECT title_override FROM asset_content_versions WHERE id=?",String.class,first)).isEqualTo("原公共名称");
            assertThat(jdbc.queryForObject("SELECT title_override FROM asset_content_versions WHERE id=?",String.class,second)).isEqualTo("独立名称");
            assertThat(jdbc.queryForObject("SELECT summary_override FROM asset_content_versions WHERE id=?",String.class,second)).isEmpty();
            var frozen=jdbc.queryForMap("SELECT authors,original_title,tagline,publish_year,publisher,language,published_date,pages,translator,isbn FROM asset_content_versions WHERE id=?",first);
            assertThat(frozen).containsEntry("original_title","Original").containsEntry("publisher","旧出版社")
                    .containsEntry("translator","旧译者").containsEntry("isbn","fixture-isbn");
            assertThat(frozen.get("authors").toString()).contains("旧作者");
            jdbc.update("UPDATE assets SET title='后来公共名称',summary='后来公共简介' WHERE id=?",owner);
            jdbc.update("UPDATE book_details SET publisher='后来出版社' WHERE asset_id=?",owner);
            jdbc.update("UPDATE creators SET name='后来公共人物名称' WHERE id=?",creator);
            assertThat(jdbc.queryForMap("SELECT authors,original_title,tagline,publish_year,publisher,language,published_date,pages,translator,isbn FROM asset_content_versions WHERE id=?",first)).isEqualTo(frozen);
            assertThat(jdbc.queryForObject("SELECT title_override FROM asset_content_versions WHERE id=?",String.class,first)).isEqualTo("原公共名称");
            assertThat(jdbc.queryForObject("SELECT count(*) FROM asset_content_versions WHERE asset_id=?",Integer.class,owner)).isEqualTo(2);
            assertThat(flyway.migrate().migrationsExecuted).isZero();
            assertThatThrownBy(()->jdbc.update("UPDATE asset_content_versions SET authors='{}'::jsonb WHERE id=?",first))
                    .isInstanceOf(org.springframework.dao.DataIntegrityViolationException.class);
            jdbc.update("""
                    UPDATE book_details SET subtitle=?,series_name=?,series_number=1.25,total_books=12,rating=8.5,
                    extra_data='{"translator":"discard-duplicate","isbn":"discard-duplicate","publishedDateText":"2020","editionNote":{"value":"原扩展资料"}}'
                    WHERE asset_id=?
                    ""","原副标题","原系列",owner);
            var detailsMigration=Flyway.configure().dataSource(url,USER,PASSWORD).target("22").cleanDisabled(true).load();
            assertThat(detailsMigration.migrate().migrationsExecuted).isEqualTo(1);
            var frozenDetails=jdbc.queryForMap("SELECT subtitle,series_name,series_number,total_books,rating,extra_data FROM asset_content_versions WHERE id=?",first);
            assertThat(frozenDetails).containsEntry("subtitle","原副标题").containsEntry("series_name","原系列")
                    .containsEntry("total_books",12);
            assertThat(frozenDetails.get("rating")).isEqualTo(new java.math.BigDecimal("8.5"));
            assertThat(frozenDetails.get("extra_data").toString()).contains("原扩展资料").doesNotContain("discard-duplicate","publishedDateText");
            jdbc.update("UPDATE book_details SET subtitle='后来副标题',rating=1.0,extra_data='{}' WHERE asset_id=?",owner);
            assertThat(jdbc.queryForMap("SELECT subtitle,series_name,series_number,total_books,rating,extra_data FROM asset_content_versions WHERE id=?",first)).isEqualTo(frozenDetails);
            assertThat(jdbc.queryForMap("SELECT subtitle,series_name,series_number,total_books,rating,extra_data FROM asset_content_versions WHERE id=?",second)).isEqualTo(frozenDetails);
            assertThat(jdbc.queryForObject("SELECT count(*) FROM asset_content_versions WHERE asset_id=?",Integer.class,owner)).isEqualTo(2);
            assertThat(detailsMigration.migrate().migrationsExecuted).isZero();
            jdbc.update("UPDATE asset_content_versions SET subtitle=? WHERE id=?","很长的副标题".repeat(500),first);
            assertThat(jdbc.queryForObject("SELECT subtitle FROM asset_content_versions WHERE id=?",String.class,first))
                    .isEqualTo("很长的副标题".repeat(500));
            assertThatThrownBy(()->jdbc.update("UPDATE asset_content_versions SET extra_data='[]'::jsonb WHERE id=?",first))
                    .isInstanceOf(org.springframework.dao.DataIntegrityViolationException.class);
            UUID tag=UUID.randomUUID(),category=UUID.randomUUID();
            jdbc.update("INSERT INTO tags(id,name) VALUES(?,'原标签')",tag);
            jdbc.update("INSERT INTO categories(id,name,media_type) VALUES(?,'原分类','BOOK')",category);
            jdbc.update("INSERT INTO asset_tags VALUES(?,?)",owner,tag);
            jdbc.update("INSERT INTO asset_categories VALUES(?,?)",owner,category);
            jdbc.update("INSERT INTO asset_creators(id,asset_id,creator_id,role) VALUES(?,?,?,'EDITOR')",UUID.randomUUID(),owner,creator);
            jdbc.update("INSERT INTO external_ids(id,asset_id,source,identifier,url,metadata) VALUES(?,?,'fixture','source-id','https://example.com/item','{\"edition\":\"原版本注记\"}')",UUID.randomUUID(),owner);
            var relationsMigration=Flyway.configure().dataSource(url,USER,PASSWORD).target("23").cleanDisabled(true).load();
            assertThat(relationsMigration.migrate().migrationsExecuted).isEqualTo(1);
            assertThat(jdbc.queryForObject("SELECT count(*) FROM version_tags",Integer.class)).isEqualTo(2);
            assertThat(jdbc.queryForObject("SELECT count(*) FROM version_categories",Integer.class)).isEqualTo(2);
            var frozenRelations=jdbc.queryForMap("SELECT contributors,external_identifiers FROM asset_content_versions WHERE id=?",second);
            assertThat(frozenRelations.get("contributors").toString()).contains("EDITOR","后来公共人物名称").doesNotContain("AUTHOR");
            assertThat(frozenRelations.get("external_identifiers").toString()).contains("source-id","原版本注记");
            jdbc.update("DELETE FROM asset_tags WHERE asset_id=?",owner);
            jdbc.update("DELETE FROM external_ids WHERE asset_id=?",owner);
            assertThat(jdbc.queryForMap("SELECT contributors,external_identifiers FROM asset_content_versions WHERE id=?",second)).isEqualTo(frozenRelations);
            assertThat(relationsMigration.migrate().migrationsExecuted).isZero();
            jdbc.update("UPDATE assets SET locked_fields='[\"title\",\"author\"]'::jsonb WHERE id=?",owner);
            jdbc.update("UPDATE book_details SET locked_fields='[\"publisher\",\"title\"]'::jsonb WHERE asset_id=?",owner);
            var locksMigration=Flyway.configure().dataSource(url,USER,PASSWORD).target("24").cleanDisabled(true).load();
            assertThat(locksMigration.migrate().migrationsExecuted).isEqualTo(1);
            assertThat(jdbc.queryForList("SELECT jsonb_array_elements_text(locked_fields) FROM asset_content_versions WHERE id=?",String.class,second))
                    .containsExactlyInAnyOrder("title","author","publisher");
            jdbc.update("UPDATE assets SET locked_fields='[]' WHERE id=?",owner);
            jdbc.update("UPDATE book_details SET locked_fields='[]' WHERE asset_id=?",owner);
            assertThat(jdbc.queryForList("SELECT jsonb_array_elements_text(locked_fields) FROM asset_content_versions WHERE id=?",String.class,second))
                    .containsExactlyInAnyOrder("title","author","publisher");
            assertThat(locksMigration.migrate().migrationsExecuted).isZero();
            assertThatThrownBy(()->jdbc.update("UPDATE asset_content_versions SET locked_fields='{}' WHERE id=?",second))
                    .isInstanceOf(org.springframework.dao.DataIntegrityViolationException.class);
            jdbc.update("INSERT INTO media_ratings(id,asset_id,source_platform,rating_value,max_value,rating_count) VALUES(?,?,'fixture',8.5,10,20)",UUID.randomUUID(),owner);
            jdbc.update("INSERT INTO media_reviews(id,asset_id,author,content,source_platform) VALUES(?,?,'评论者','旧来源评论','fixture')",UUID.randomUUID(),owner);
            jdbc.update("INSERT INTO asset_characters(id,asset_id,character_name,character_type) VALUES(?,?,'旧角色','PROTAGONIST')",UUID.randomUUID(),owner);
            var sourcesMigration=Flyway.configure().dataSource(url,USER,PASSWORD).target("25").cleanDisabled(true).load();
            assertThat(sourcesMigration.migrate().migrationsExecuted).isEqualTo(1);
            for(String table:java.util.List.of("media_ratings","media_reviews","asset_characters")) {
                assertThat(jdbc.queryForObject("SELECT count(*) FROM "+table+" WHERE content_version_id IS NOT NULL",Integer.class)).isEqualTo(2);
                assertThat(jdbc.queryForObject("SELECT count(*) FROM "+table+" WHERE content_version_id IS NULL",Integer.class)).isEqualTo(1);
            }
            jdbc.update("UPDATE media_reviews SET content='改变公共评论' WHERE content_version_id IS NULL");
            assertThat(jdbc.queryForObject("SELECT content FROM media_reviews WHERE content_version_id=?",String.class,second)).isEqualTo("旧来源评论");
            assertThat(sourcesMigration.migrate().migrationsExecuted).isZero();
            assertThatThrownBy(()->jdbc.update("INSERT INTO media_ratings(id,asset_id,content_version_id,source_platform,rating_value,max_value) VALUES(?,?,?,'fixture',1,10)",UUID.randomUUID(),owner,second))
                    .isInstanceOf(org.springframework.dao.DataIntegrityViolationException.class);
            UUID image=UUID.randomUUID();
            jdbc.update("INSERT INTO asset_attachments(id,asset_id,storage_node_id,attachment_role,file_name,relative_path,is_primary) VALUES(?,?,?,'COVER','fixture.jpg','/fixture/cover.jpg',true)",image,owner,node);
            var imagesMigration=Flyway.configure().dataSource(url,USER,PASSWORD).target("26").cleanDisabled(true).load();
            assertThat(imagesMigration.migrate().migrationsExecuted).isEqualTo(1);
            assertThat(jdbc.queryForObject("SELECT count(*) FROM version_attachments WHERE attachment_id=?",Integer.class,image)).isEqualTo(2);
            assertThat(jdbc.queryForObject("SELECT cover_attachment_id FROM asset_content_versions WHERE id=?",UUID.class,second)).isEqualTo(image);
            jdbc.update("UPDATE asset_attachments SET is_primary=false WHERE id=?",image);
            assertThat(jdbc.queryForObject("SELECT cover_attachment_id FROM asset_content_versions WHERE id=?",UUID.class,second)).isEqualTo(image);
            assertThat(imagesMigration.migrate().migrationsExecuted).isZero();
            var stagingMigration=Flyway.configure().dataSource(url,USER,PASSWORD).target("27").cleanDisabled(true).load();
            assertThat(stagingMigration.migrate().migrationsExecuted).isEqualTo(1);
            assertThat(stagingMigration.migrate().migrationsExecuted).isZero();
            UUID job=UUID.randomUUID(),run=UUID.randomUUID(),task=UUID.randomUUID();
            jdbc.update("INSERT INTO pipeline_jobs(id,status,graph_definition) VALUES(?,'IDLE','{}')",job);
            jdbc.update("INSERT INTO pipeline_runs(id,job_id,status,trigger_type,graph_definition_snapshot,compiled_plan_snapshot) VALUES(?,?,'SUCCESS','MANUAL','{}','{}')",run,job);
            jdbc.update("UPDATE asset_content_versions SET registration_hash=?,registration_identity=jsonb_build_object('rawHash',?::text) WHERE id=?",
                    "b".repeat(64),"c".repeat(64),second);
            jdbc.update("INSERT INTO pipeline_tasks(id,job_id,run_id,status,asset_id,content_version_id) VALUES(?,?,?,'SUCCESS',?,?)",task,job,run,owner,second);
            jdbc.update("INSERT INTO pipeline_source_arbitrations(id,task_id,run_id,source_id,status,created_at,updated_at) VALUES(?,?,?,'fixture','RESOLVED',now(),now())",UUID.randomUUID(),task,run);
            jdbc.update("INSERT INTO pipeline_metadata_decisions(id,task_id,run_id,status,missing_fields_json,created_at,updated_at) VALUES(?,?,?,'WAIVED','[\"title\"]',now(),now())",UUID.randomUUID(),task,run);
            var evidenceMigration=Flyway.configure().dataSource(url,USER,PASSWORD).target("28").cleanDisabled(true).load();
            assertThat(evidenceMigration.migrate().migrationsExecuted).isEqualTo(1);
            assertThat(jdbc.queryForObject("SELECT input_content_hash FROM pipeline_tasks WHERE id=?",String.class,task)).isEqualTo("c".repeat(64));
            assertThatThrownBy(()->jdbc.update("UPDATE pipeline_tasks SET input_content_hash='invalid' WHERE id=?",task))
                    .isInstanceOf(org.springframework.dao.DataIntegrityViolationException.class);
            assertThatThrownBy(()->jdbc.update("UPDATE pipeline_tasks SET input_history='{}' WHERE id=?",task))
                    .isInstanceOf(org.springframework.dao.DataIntegrityViolationException.class);
            for(String table:java.util.List.of("pipeline_source_arbitrations","pipeline_metadata_decisions","pipeline_asset_decisions"))
                jdbc.update("UPDATE "+table+" SET input_retired=true WHERE task_id=?",task);
            jdbc.update("INSERT INTO pipeline_source_arbitrations(id,task_id,run_id,source_id,status,created_at,updated_at) VALUES(?,?,?,'fixture','PENDING',now(),now())",UUID.randomUUID(),task,run);
            jdbc.update("INSERT INTO pipeline_metadata_decisions(id,task_id,run_id,status,missing_fields_json,created_at,updated_at) VALUES(?,?,?,'PENDING','[\"title\"]',now(),now())",UUID.randomUUID(),task,run);
            assertThat(jdbc.queryForObject("SELECT count(*) FROM pipeline_source_arbitrations WHERE task_id=?",Integer.class,task)).isEqualTo(2);
            assertThat(jdbc.queryForObject("SELECT count(*) FROM pipeline_metadata_decisions WHERE task_id=?",Integer.class,task)).isEqualTo(2);
            assertThatThrownBy(()->jdbc.update("INSERT INTO pipeline_source_arbitrations(id,task_id,run_id,source_id,status,created_at,updated_at) VALUES(?,?,?,'fixture','PENDING',now(),now())",UUID.randomUUID(),task,run))
                    .isInstanceOf(org.springframework.dao.DataIntegrityViolationException.class);
            assertThatThrownBy(()->jdbc.update("INSERT INTO pipeline_metadata_decisions(id,task_id,run_id,status,missing_fields_json,created_at,updated_at) VALUES(?,?,?,'PENDING','[]',now(),now())",UUID.randomUUID(),task,run))
                    .isInstanceOf(org.springframework.dao.DataIntegrityViolationException.class);
            assertThat(evidenceMigration.migrate().migrationsExecuted).isZero();
            assertThat(jdbc.queryForObject("SELECT count(*) FROM asset_content_versions WHERE asset_id=?",Integer.class,owner)).isEqualTo(2);
            jdbc.update("DELETE FROM asset_content_versions WHERE id=?",first);
            assertThat(jdbc.queryForObject("SELECT count(*) FROM version_attachments WHERE attachment_id=?",Integer.class,image)).isEqualTo(1);
            assertThat(jdbc.queryForObject("SELECT count(*) FROM asset_attachments WHERE id=?",Integer.class,image)).isEqualTo(1);
            for(String table:java.util.List.of("media_ratings","media_reviews","asset_characters"))
                assertThat(jdbc.queryForObject("SELECT count(*) FROM "+table+" WHERE content_version_id IS NOT NULL",Integer.class)).isEqualTo(1);
            assertThat(jdbc.queryForObject("SELECT count(*) FROM version_tags",Integer.class)).isEqualTo(1);
            assertThat(jdbc.queryForObject("SELECT count(*) FROM version_categories",Integer.class)).isEqualTo(1);
            assertThat(jdbc.queryForObject("SELECT count(*) FROM tags WHERE id=?",Integer.class,tag)).isEqualTo(1);
            assertThatThrownBy(()->jdbc.update("DELETE FROM tags WHERE id=?",tag)).isInstanceOf(org.springframework.dao.DataIntegrityViolationException.class);
        } finally { drop(database);Runtime.getRuntime().removeShutdownHook(hook); }
    }

    private static UUID insertVersion(JdbcTemplate jdbc,UUID owner,UUID node,String title,String summary) {
        UUID file=UUID.randomUUID(),version=UUID.randomUUID();
        jdbc.update("""
                INSERT INTO asset_files(id,asset_id,storage_node_id,media_category,media_format,mime_type,remote_path,file_name,media_details)
                VALUES(?,?,?,'BOOK','TXT','text/plain',?,'fixture.txt','{}')
                """,file,owner,node,"/fixture/"+file);
        jdbc.update("""
                INSERT INTO asset_content_versions(id,asset_id,document_file_id,created_at,content_hash,logical_name,
                    source_format,charset_name,line_count,non_whitespace_char_count,chapter_catalog,title_override,summary_override)
                VALUES(?,?,?,CURRENT_TIMESTAMP,?,'fixture.txt','TXT','UTF-8',1,10,'{}',?,?)
                """,version,owner,file,"a".repeat(64),title,summary);
        return version;
    }

    private static void drop(String database) {
        try(var c=DriverManager.getConnection(ADMIN,USER,PASSWORD);var s=c.createStatement()) {
            s.execute("DROP DATABASE IF EXISTS "+database+" WITH (FORCE)");
        } catch(Exception failure) { throw new IllegalStateException("隔离测试库清理失败",failure); }
    }
}
