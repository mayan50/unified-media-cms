package com.unifiedmedia.cms.ai;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.unifiedmedia.cms.plugin.BookPluginCatalog;
import com.unifiedmedia.cms.plugin.Pf4jPluginManager;
import com.unifiedmedia.cms.plugin.PluginDescriptorSnapshot;
import org.springframework.beans.factory.ObjectProvider;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import java.sql.DriverManager;
import java.util.*;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

/** 删除预检占用明细：真实 Flyway/PG，三张占用表逐一可见，插件带回显示名。 */
@SpringBootTest(webEnvironment=SpringBootTest.WebEnvironment.NONE)
@DirtiesContext(classMode=DirtiesContext.ClassMode.AFTER_CLASS)
class AiCatalogUsageIntegrationTest {
    static final String db="ai_usage_it_"+UUID.randomUUID().toString().replace("-","").substring(0,10);
    static final String admin=System.getenv().getOrDefault("IT_ADMIN_URL","jdbc:postgresql://localhost:5432/postgres");
    static final String user=System.getenv().getOrDefault("IT_ADMIN_USERNAME",System.getProperty("user.name"));
    static final String password=System.getenv().getOrDefault("IT_ADMIN_PASSWORD","");
    static {
        try(var c=DriverManager.getConnection(admin,user,password);var s=c.createStatement()){s.execute("CREATE DATABASE "+db);}
        catch(Exception e){throw new IllegalStateException("Could not create isolated test database",e);}
        Runtime.getRuntime().addShutdownHook(new Thread(AiCatalogUsageIntegrationTest::cleanup));
    }
    static void cleanup(){try(var c=DriverManager.getConnection(admin,user,password);var s=c.createStatement()){s.execute("DROP DATABASE IF EXISTS "+db+" WITH (FORCE)");}catch(Exception ignored){}}
    @AfterAll static void after(){cleanup();}
    @DynamicPropertySource static void properties(DynamicPropertyRegistry p){
        p.add("spring.datasource.url",()->admin.replaceAll("/[^/]*$","/"+db));p.add("spring.datasource.username",()->user);p.add("spring.datasource.password",()->password);
        p.add("cms.security.secrets.master-key",()->Base64.getEncoder().encodeToString(new byte[32]));p.add("cms.metadata-cache.redis-host",()->"");
    }
    @Autowired JdbcTemplate jdbc;
    @Autowired ObjectMapper mapper;
    @Autowired AiHttp http;
    UUID service,modelBound,modelFree;
    AiCatalogService catalog;

    @BeforeEach void seed(){
        // 插件目录为受管快照；这里用 Mockito 固定一个插件显示名，专测「插件 ID→显示名」映射本身。
        var plugins=mock(Pf4jPluginManager.class);
        var descriptor=new PluginDescriptorSnapshot("book-content-analysis","1.0.0","fixture-provider","图书内容分析","fixture", org.pf4j.PluginState.STARTED,List.of(),List.of());
        when(plugins.captureBookPluginCatalog()).thenReturn(List.of(new BookPluginCatalog.Entry(descriptor,List.of())));
        @SuppressWarnings("unchecked") var provider=mock(ObjectProvider.class);
        when(provider.getIfAvailable()).thenReturn(plugins);
        catalog=new AiCatalogService(jdbc,mapper,null,null,http,provider);
        service=UUID.randomUUID();modelBound=UUID.randomUUID();modelFree=UUID.randomUUID();
        jdbc.update("INSERT INTO ai_service_connections(id,name,protocol,base_url) VALUES (?,?,'openai','http://127.0.0.1:9/v1')",service,"fixture-service");
        jdbc.update("INSERT INTO ai_models(id,service_id,model_key,name) VALUES (?,?,'bound-model','绑定模型')",modelBound,service);
        jdbc.update("INSERT INTO ai_models(id,service_id,model_key,name) VALUES (?,?,'free-model','自由模型')",modelFree,service);
        jdbc.update("INSERT INTO ai_plugin_model_bindings(plugin_id,node_type,field_key,model_id) VALUES ('book-content-analysis','BookContentAnalysisNode','model',?)",modelBound);
        jdbc.update("INSERT INTO ai_plugin_model_bindings(plugin_id,node_type,field_key,model_id) VALUES ('book-metadata','BookIdentityExtractorNode','aiModel',?)",modelBound);
        jdbc.update("UPDATE internet_metadata_settings SET model_id=?",modelBound);
        jdbc.update("INSERT INTO ai_model_bindings(purpose,model_id) VALUES ('book_analysis',?)",modelBound);
    }
    void clearReferences(){
        jdbc.update("DELETE FROM ai_plugin_model_bindings WHERE model_id=?",modelBound);
        jdbc.update("UPDATE internet_metadata_settings SET model_id=NULL");
        jdbc.update("DELETE FROM ai_model_bindings WHERE model_id=?",modelBound);
    }
    @AfterEach void drain(){
        jdbc.update("DELETE FROM ai_plugin_model_bindings WHERE model_id=?",modelBound);
        jdbc.update("UPDATE internet_metadata_settings SET model_id=NULL");
        jdbc.update("DELETE FROM ai_model_bindings WHERE model_id=?",modelBound);
        jdbc.update("DELETE FROM ai_models WHERE service_id=?",service);
        jdbc.update("DELETE FROM ai_service_connections WHERE id=?",service);
    }
    @Test void preflightListsNamedCallersForBlockingModelOnly(){
        var usages=catalog.usages(service);
        // 只有被占用的模型进入明细；自由模型不打扰
        assertThat(usages).hasSize(1);
        var usage=usages.get(0);
        assertThat(usage.id()).isEqualTo(modelBound);
        assertThat(usage.modelKey()).isEqualTo("bound-model");
        assertThat(usage.name()).isEqualTo("绑定模型");
        // 插件绑定带回显示名与节点/字段；未加载的插件回退插件 ID
        var pluginRows=usage.usages().stream().filter(u->"plugin".equals(u.kind())).toList();
        assertThat(pluginRows).hasSize(2);
        assertThat(pluginRows.get(0).pluginId()).isEqualTo("book-content-analysis");
        assertThat(pluginRows.get(0).pluginName()).isEqualTo("图书内容分析");
        assertThat(pluginRows.get(0).nodeType()).isEqualTo("BookContentAnalysisNode");
        assertThat(pluginRows.get(0).fieldKey()).isEqualTo("model");
        assertThat(pluginRows.get(1).pluginId()).isEqualTo("book-metadata");
        assertThat(pluginRows.get(1).pluginName()).isEqualTo("book-metadata");
        assertThat(usage.usages()).anyMatch(u->"internet".equals(u.kind()));
        assertThat(usage.usages()).anyMatch(u->"purpose".equals(u.kind())&&"book_analysis".equals(u.purpose()));
        // 删除守卫与预检同一口径：占用未清前拒绝
        assertThat(catchThrowable(()->catalog.delete(service))).hasMessageContaining("仍被插件使用");
    }
    @Test void clearAllListedReferencesThenDeleteSucceeds(){
        clearReferences();
        assertThat(catalog.usages(service)).isEmpty();
        assertThat(catchThrowable(()->catalog.delete(service))).doesNotThrowAnyException();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM ai_models WHERE service_id=?",Integer.class,service)).isZero();
    }
}
