package com.unifiedmedia.cms.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.jdbc.datasource.SingleConnectionDataSource;
import java.sql.DriverManager;
import java.util.*;
import static org.assertj.core.api.Assertions.*;

/** Real PostgreSQL queries on connection-owned TEMP tables; no main database records or migrations. */
class WorkSeriesQueryIntegrationTest {
    SingleConnectionDataSource data; JdbcTemplate jdbc; WorkSeriesService series;
    @BeforeEach void setup()throws Exception {
        var connection=DriverManager.getConnection(System.getenv().getOrDefault("IT_ADMIN_URL","jdbc:postgresql://localhost:5432/postgres"),
                System.getenv().getOrDefault("IT_ADMIN_USERNAME",System.getProperty("user.name")),System.getenv().getOrDefault("IT_ADMIN_PASSWORD",""));
        data=new SingleConnectionDataSource(connection,true);jdbc=new JdbcTemplate(data);
        jdbc.execute("CREATE TEMP TABLE library_asset_summaries(id uuid PRIMARY KEY,title text,author_names jsonb,series_name text,media_type text)");
        jdbc.execute("CREATE TEMP TABLE book_work_metadata(asset_id uuid PRIMARY KEY,series_number numeric)");
        jdbc.execute("CREATE TEMP TABLE book_details(asset_id uuid PRIMARY KEY,series_number numeric)");
        jdbc.execute("CREATE TEMP TABLE collection_groups(id uuid PRIMARY KEY,asset_id uuid,library_id uuid,adopted_metadata jsonb,created_at timestamp DEFAULT now())");
        series=new WorkSeriesService(new NamedParameterJdbcTemplate(data),new ObjectMapper());
    }
    @AfterEach void cleanup(){if(data!=null)data.destroy();}
    UUID work(String title,String author,String name,String ordinal) {
        UUID id=UUID.randomUUID();jdbc.update("INSERT INTO library_asset_summaries VALUES(?,?,jsonb_build_array(CAST(? AS text)),?,'BOOK')",id,title,author,name);
        jdbc.update("INSERT INTO book_work_metadata VALUES(?,CAST(? AS numeric))",id,ordinal);return id;
    }
    void group(UUID asset,UUID library,String metadata){jdbc.update("INSERT INTO collection_groups(id,asset_id,library_id,adopted_metadata) VALUES(?,?,?,CAST(? AS jsonb))",UUID.randomUUID(),asset,library,metadata);}

    @Test void threeDistinctWorksNavigateInNumericOrderWithoutCrossAuthorMerge() {
        UUID third=work("第十册","作者甲","星海","10"),first=work("第一册","作者甲","星海","1"),second=work("第二册","作者甲","星海","2");
        work("同名另一套","作者乙","星海","0");work("题名相似但无系列","作者甲",null,null);
        var page=series.browse(first,null,0,20);
        assertThat(page.members()).extracting(WorkSeriesService.Member::assetId).containsExactly(first,second,third);
        assertThat(page.total()).isEqualTo(3);assertThat(page.authorQualified()).isTrue();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM library_asset_summaries",Long.class)).isEqualTo(5);
        assertThat(series.browse(first,null,1,2).members()).extracting(WorkSeriesService.Member::assetId).containsExactly(third);
    }
    @Test void adoptedSeriesIsScopedAndExplicitClearDoesNotResurrectOldWorkSeries() {
        UUID libA=UUID.randomUUID(),libB=UUID.randomUUID();
        UUID first=work("甲","作者甲","旧系列","4"),second=work("乙","作者甲",null,null),outside=work("库外","作者甲","新系列","3");
        group(first,libA,"{\"series\":\"新系列\",\"seriesNumber\":1}");group(second,libA,"{\"seriesName\":\"新系列\",\"seriesNumber\":\"2\"}");group(outside,libB,"{}");
        var page=series.browse(first,libA,0,20);
        assertThat(page.members()).extracting(WorkSeriesService.Member::assetId).containsExactly(first,second);
        assertThat(page.evidence()).isEqualTo("GROUP_ADOPTED");
        jdbc.update("UPDATE collection_groups SET adopted_metadata='{\"series\":\"\"}' WHERE asset_id=?",first);
        assertThat(series.browse(first,libA,0,20).name()).isEmpty();
        assertThatThrownBy(()->series.browse(first,libB,0,20)).hasMessageContaining("当前资源库");
    }
    @Test void unknownAuthorDoesNotAssociateCommonSeriesNameAndInvalidOrdinalIsUnknown() {
        UUID first=work("甲","作者未知","全集",null);work("乙","作者未知","全集",null);
        var page=series.browse(first,null,0,20);
        assertThat(page.members()).extracting(WorkSeriesService.Member::assetId).containsExactly(first);
        assertThat(page.authorQualified()).isFalse();
        group(first,UUID.randomUUID(),"{\"series\":\"全集\",\"seriesNumber\":\"not-a-number\"}");
        assertThat(series.browse(first,null,0,20).members().get(0).number()).isNull();
        assertThatThrownBy(()->series.browse(first,null,0,101)).isInstanceOf(IllegalArgumentException.class);
    }
}
