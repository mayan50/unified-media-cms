package com.unifiedmedia.cms.plugin;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpServer;
import com.unifiedmedia.cms.pipeline.core.*;
import com.unifiedmedia.cms.pipeline.graph.*;
import com.unifiedmedia.cms.pipeline.spi.*;
import com.unifiedmedia.cms.security.resolve.*;
import com.unifiedmedia.cms.entity.*;
import com.unifiedmedia.cms.repository.*;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import java.sql.DriverManager;
import java.util.*;
import java.util.concurrent.atomic.AtomicInteger;
import static org.junit.jupiter.api.Assertions.*;

/** Real PG/Flyway/managed credentials/HTTP. Fixture brands are not production plugins. */
@SpringBootTest(webEnvironment=SpringBootTest.WebEnvironment.NONE)
@DirtiesContext(classMode=DirtiesContext.ClassMode.AFTER_CLASS)
class PluginConfigurationIntegrationTest {
    static final String db="plugin_contract_it_"+UUID.randomUUID().toString().replace("-","").substring(0,10);
    static final String admin=System.getenv().getOrDefault("IT_ADMIN_URL","jdbc:postgresql://localhost:5432/postgres"),user=System.getenv().getOrDefault("IT_ADMIN_USERNAME",System.getProperty("user.name")),password=System.getenv().getOrDefault("IT_ADMIN_PASSWORD","");
    static{try(var c=DriverManager.getConnection(admin,user,password);var s=c.createStatement()){s.execute("CREATE DATABASE "+db);}catch(Exception failure){throw new IllegalStateException(failure);}Runtime.getRuntime().addShutdownHook(new Thread(PluginConfigurationIntegrationTest::drop));}
    static void drop(){try(var c=DriverManager.getConnection(admin,user,password);var s=c.createStatement()){s.execute("DROP DATABASE IF EXISTS "+db+" WITH (FORCE)");}catch(Exception ignored){}}
    @AfterAll static void cleanup(){drop();}
    @DynamicPropertySource static void properties(DynamicPropertyRegistry p){p.add("spring.datasource.url",()->admin.replaceAll("/[^/]*$","/"+db));p.add("spring.datasource.username",()->user);p.add("spring.datasource.password",()->password);p.add("cms.security.secrets.master-key",()->Base64.getEncoder().encodeToString(new byte[32]));p.add("cms.metadata-cache.redis-host",()->"");}
    @Autowired WebSearchSettingsService searchSettings;@Autowired WebSearchProviderRegistry searchRegistry;@Autowired InternetMetadataSettingsService internet;
    @Autowired WebSearchCapabilityService gateway;@Autowired NodeDefaultSettingsService nodeSettings;@Autowired SourceSearchService sources;
    @Autowired org.springframework.jdbc.core.JdbcTemplate jdbc;@Autowired ObjectMapper mapper;@Autowired PipelineJobRepository jobs;@Autowired PipelineRunRepository runs;@Autowired PipelineTaskRepository tasks;
    @Autowired com.unifiedmedia.cms.security.validation.CredentialPersistenceStartupValidator audit;
    @Autowired PipelineSecretResolver secretResolver;
    @org.springframework.boot.test.mock.mockito.SpyBean Pf4jPluginManager plugins;
    @Autowired com.unifiedmedia.cms.product.BookMetadataConfiguration metadataConfiguration;
    @Autowired com.unifiedmedia.cms.product.BookMetadataStage metadataStage;
    @Autowired SearchProviderRegistry sourceProviders;
    HttpServer server;String endpoint;final AtomicInteger searches=new AtomicInteger(),checks=new AtomicInteger();
    final java.util.concurrent.atomic.AtomicReference<String> authorization=new java.util.concurrent.atomic.AtomicReference<>(),tenantHeader=new java.util.concurrent.atomic.AtomicReference<>();
    static SecretFieldUpdate replace(String value){return new SecretFieldUpdate(SecretUpdateAction.REPLACE,value);}
    static final List<ConfigFieldDef> FIELDS=List.of(ConfigFieldDef.url("endpoint","实例地址",""),ConfigFieldDef.select("locale","语言","zh",List.of("zh","en")),ConfigFieldDef.secret("token","访问令牌"),ConfigFieldDef.secret("tenant","租户密钥"));
    @BeforeEach void setup()throws Exception{
        jdbc.update("DELETE FROM app_settings WHERE setting_key IN ('plugin.web-search.generic-search','plugin.web-search.generic-search.secrets','plugin.node.FixtureRemoteSource','plugin.node.FixtureRemoteSource.secrets')");
        jdbc.update("DELETE FROM web_search_budget WHERE provider='generic-search'");
        jdbc.update("UPDATE internet_metadata_settings SET providers='[]',search_mode='SEQUENTIAL',revision=0,model_id=NULL");
        server=HttpServer.create(new java.net.InetSocketAddress("127.0.0.1",0),0);
        server.createContext("/health",e->{checks.incrementAndGet();byte[] data="{}".getBytes(java.nio.charset.StandardCharsets.UTF_8);e.sendResponseHeaders(200,data.length);e.getResponseBody().write(data);e.close();});
        server.createContext("/search",e->{searches.incrementAndGet();authorization.set(e.getRequestHeaders().getFirst("Authorization"));tenantHeader.set(e.getRequestHeaders().getFirst("X-Tenant"));byte[] data="{\"title\":\"第三方作品\",\"url\":\"https://example.org/book\",\"description\":\"<em>来自第三方的资料</em>\"}".getBytes(java.nio.charset.StandardCharsets.UTF_8);e.sendResponseHeaders(200,data.length);e.getResponseBody().write(data);e.close();});
        server.start();endpoint="http://127.0.0.1:"+server.getAddress().getPort();
        searchRegistry.replaceAll(List.of(provider()),Map.of("generic-search","1.0.0"));
        var settings = new HashMap<>(plugins.captureBookSettings());
        settings.put("FixtureRemoteSource",new Pf4jPluginManager.SettingsCapability("fixture-source","1.0.0",
                new com.unifiedmedia.cms.organizer.spi.BookPluginSettings("FixtureRemoteSource",new PluginConfigurationSpec(FIELDS,Set.of("endpoint","token")))));
        org.mockito.Mockito.doReturn(Map.copyOf(settings)).when(plugins).captureBookSettings();
        var metadataPlugins = new HashMap<>(plugins.captureBookMetadata());
        metadataPlugins.put("fixture-remote",new Pf4jPluginManager.MetadataCapability("fixture-source","1.0.0",new RemoteSource()));
        org.mockito.Mockito.doReturn(Map.copyOf(metadataPlugins)).when(plugins).captureBookMetadata();
    }
    @AfterEach void stop(){server.stop(0);sourceProviders.unregister("fixture");}
    WebSearchProvider provider(){return new WebSearchProvider(){
        public String id(){return "generic-search";}public List<String> engines(){return List.of("meta","custom");}public Map<String,String> engineLabels(){return Map.of("meta","元搜索","custom","自定义引擎");}
        public PluginConfigurationSpec configuration(){return new PluginConfigurationSpec(FIELDS,Set.of("endpoint"));}
        public boolean supportsConnectionCheck(){return true;}
        public AccountInfo checkConfiguredConnection(PluginCallConfiguration c){WebSearchHttp.transport().get(java.net.URI.create(c.values().get("endpoint")+"/health"),Map.of());return null;}
        public List<Result> searchConfigured(Query query,PluginCallConfiguration c){
            var headers=new HashMap<String,String>();if(c.secret("token")!=null)headers.put("Authorization","Bearer "+new String(c.secret("token"),java.nio.charset.StandardCharsets.UTF_8));if(c.secret("tenant")!=null)headers.put("X-Tenant",new String(c.secret("tenant"),java.nio.charset.StandardCharsets.UTF_8));
            var data=WebSearchHttp.transport().get(java.net.URI.create(c.values().get("endpoint")+"/search?q="+WebSearchHttp.encode(query.text())),headers);
            return List.of(Objects.requireNonNull(WebSearchHttp.result(data,"url","description")));
        }
    };}
    WebSearchSettingsService.View configure(Map<String,SecretFieldUpdate> updates){
        var values=Map.<String,Object>of("endpoint",endpoint,"locale","zh");
        var receipt=searchSettings.check("generic-search",new WebSearchSettingsService.CheckRequest(null,false,values,updates));
        return searchSettings.save("generic-search",new WebSearchSettingsService.Update("meta",10,null,receipt.verificationToken(),values,updates));
    }
    @Test void keylessInstanceConfiguresChecksAndSearchesThroughExistingEndpoints(){
        var view=configure(Map.of());assertTrue(view.configured());assertFalse(view.keyConfigured());assertEquals("元搜索",view.engineLabels().get("meta"));
        assertTrue(view.secrets().stream().noneMatch(PluginConfigurationSupport.SecretState::required));
        assertEquals(1,searchSettings.search("generic-search",new WebSearchSettingsService.Request("作品",true)).size());
        internet.save(new InternetMetadataSettingsService.Configuration(0,null,InternetMetadataSettingsService.Mode.SEQUENTIAL,List.of(new InternetMetadataSettingsService.Choice("generic-search",true))));
        assertTrue(internet.view().providers().stream().filter(p->p.id().equals("generic-search")).findFirst().orElseThrow().configured());
    }
    @Test void multipleSecretsAreEncryptedHiddenFrozenAndCannotFollowAnEndpointChange(){
        var view=configure(Map.of("token",replace("fixture-token"),"tenant",replace("fixture-tenant")));
        String raw=jdbc.queryForObject("SELECT setting_value FROM app_settings WHERE setting_key='plugin.web-search.generic-search.secrets'",String.class);
        assertFalse(raw.contains("fixture-token"));assertFalse(raw.contains("fixture-tenant"));assertTrue(raw.contains("$secretRef"));assertFalse(mapper.valueToTree(view).toString().contains("$secretRef"));
        var frozen=searchSettings.freeze("generic-search");
        assertThrows(RuntimeException.class,()->searchSettings.check("generic-search",new WebSearchSettingsService.CheckRequest(null,false,Map.of("endpoint","http://127.0.0.1:1","locale","zh"),Map.of())));
        searchSettings.save("generic-search",new WebSearchSettingsService.Update("meta",10,null,null,null,Map.of("token",new SecretFieldUpdate(SecretUpdateAction.CLEAR,null),"tenant",new SecretFieldUpdate(SecretUpdateAction.CLEAR,null))));
        assertTrue(searchSettings.view("generic-search").configured());
        assertEquals(1,searchSettings.searchFrozen("generic-search","作品",frozen).size());assertEquals("Bearer fixture-token",authorization.get());assertEquals("fixture-tenant",tenantHeader.get());assertEquals(0,audit.auditAll().plaintext());assertEquals(0,audit.auditAll().invalidValue());
    }
    @Test void draftConnectivityUsesTemporaryAndSavedCredentialsWithoutWritingDefaults(){
        nodeSettings.saveConfiguration("fixture-source","FixtureRemoteSource",Map.of("endpoint",endpoint,"locale","en"),null,Map.of("token",replace("fixture-saved-token"),"tenant",replace("fixture-saved-tenant")));
        var before=nodeSettings.effective("FixtureRemoteSource",Map.of());
        byte[][] borrowed=new byte[1][];
        var source=new ScraperSearchProvider(){
            public String getSource(){return "fixture-draft";}
            public String getConfigurationNodeTypeId(){return "FixtureRemoteSource";}
            public Set<String> getSupportedMediaTypes(){return Set.of("Book");}
            public List<SearchFieldDef> getSearchFields(){return List.of();}
            public List<ScraperSearchResult> search(ScraperSearchRequest r){throw new AssertionError("No search expected");}
            public void checkConfiguredConnectivity(PluginCallConfiguration c){
                assertEquals("zh",c.values().get("locale"));
                borrowed[0]=c.secret("token");
                assertEquals("fixture-draft-token",new String(borrowed[0],java.nio.charset.StandardCharsets.UTF_8));
                assertEquals("fixture-saved-tenant",new String(c.secret("tenant"),java.nio.charset.StandardCharsets.UTF_8));
                WebSearchHttp.transport().get(java.net.URI.create(c.values().get("endpoint")+"/health"),Map.of());
            }
        };
        sourceProviders.register(source);
        var draft=new NodeDefaultSettingsController.ConfigurationUpdate(Map.of("endpoint",endpoint,"locale","zh"),null,Map.of("token",replace("fixture-draft-token")));
        assertEquals(ScraperSearchProvider.CookieStatus.NOT_CONFIGURED,sources.checkConnectivity(source,"fixture-source",draft));
        assertEquals(1,checks.get());assertEquals(0,searches.get());
        assertArrayEquals(new byte[borrowed[0].length],borrowed[0]);
        assertEquals(before,nodeSettings.effective("FixtureRemoteSource",Map.of()));
        assertEquals(0,audit.auditAll().plaintext());
    }
    @Test void manualAndAutomaticSourceReceiveTheSameDeclaredOrdinaryAndSecretConfiguration() throws Exception {
        nodeSettings.saveConfiguration("fixture-source","FixtureRemoteSource",Map.of("endpoint",endpoint,"locale","en"),null,Map.of("token",replace("fixture-source-token"),"tenant",replace("fixture-source-tenant")));
        var view=nodeSettings.view("fixture-source","FixtureRemoteSource");assertEquals(2,view.secrets().size());assertFalse(mapper.valueToTree(view).toString().contains("fixture-source-token"));
        var source=new ScraperSearchProvider(){
            public String getSource(){return "fixture";}public String getConfigurationNodeTypeId(){return "FixtureRemoteSource";}public Set<String> getSupportedMediaTypes(){return Set.of("Book");}public List<SearchFieldDef> getSearchFields(){return List.of();}
            public List<ScraperSearchResult> search(ScraperSearchRequest r){throw new AssertionError("Must use configured search");}
            public List<ScraperSearchResult> searchConfigured(ScraperSearchRequest r,PluginCallConfiguration c){assertEquals(endpoint,c.values().get("endpoint"));assertEquals("en",c.values().get("locale"));assertEquals("fixture-source-token",new String(c.secret("token"),java.nio.charset.StandardCharsets.UTF_8));return List.of();}
            public void checkConfiguredConnectivity(PluginCallConfiguration c){WebSearchHttp.transport().get(java.net.URI.create(c.values().get("endpoint")+"/health"),Map.of());}
        };
        sourceProviders.register(source);assertTrue(nodeSettings.view("fixture-source","FixtureRemoteSource").connectionCheckSupported());
        assertEquals(ScraperSearchProvider.CookieStatus.NOT_CONFIGURED,sources.checkConnectivity(source));assertEquals(1,checks.get());
        assertTrue(sources.search(source,new ScraperSearchRequest()).isEmpty());
        var effective=nodeSettings.effective("FixtureRemoteSource",Map.of());assertTrue(effective.get("token") instanceof Map);assertEquals(endpoint,effective.get("endpoint"));
        var frozen=metadataConfiguration.freeze(List.of("fixture-remote"),Map.of()).lookup("作品",null,null,Map.of());
        var resources=new com.unifiedmedia.cms.product.BookMetadataLookupPlan.Resources(MetadataLookupCache.none(),
                reference->secretResolver.resolveSensitiveValue(reference).orElseThrow());
        metadataStage.execute(frozen.sources(),id->frozen.input(id,resources,()->{}),(plan,result)->{},()->{});
        assertEquals("fixture-source-token",authorization.get());assertEquals("fixture-source-tenant",tenantHeader.get());
        assertEquals(1,searches.get());
        assertThrows(IllegalArgumentException.class,()->nodeSettings.saveConfiguration("fixture-source","FixtureRemoteSource",Map.of("endpoint",endpoint),null,Map.of("undeclared",replace("not-saved"))));
        assertEquals(0,audit.auditAll().plaintext());
    }
    static class RemoteSource implements com.unifiedmedia.cms.organizer.spi.BookMetadataPlugin {
        public String sourceId(){return "fixture-remote";}
        public Declaration declaration(){return new Declaration("FixtureRemoteSource","Fixture remote",false,
                new PluginConfigurationSpec(FIELDS,Set.of("endpoint","token")),Set.of());}
        public Result lookup(Input input){throw new AssertionError("Must use configured direct lookup");}
        public Result lookupConfigured(Input input,PluginCallConfiguration configuration){
            input.cancellationCheckpoint().run();
            var headers=new HashMap<String,String>();
            for(String key:List.of("token","tenant"))
                headers.put(key.equals("token")?"Authorization":"X-Tenant",
                        new String(configuration.secret(key),java.nio.charset.StandardCharsets.UTF_8));
            WebSearchHttp.transport().get(java.net.URI.create(configuration.values().get("endpoint")+"/search"),headers);
            return new Result(Status.NOT_FOUND,Map.of(),null,false,List.of(),null);
        }
    }
    WebSearchCapability.Context context(){
        configure(Map.of());internet.save(new InternetMetadataSettingsService.Configuration(0,null,InternetMetadataSettingsService.Mode.SEQUENTIAL,List.of(new InternetMetadataSettingsService.Choice("generic-search",true))));
        var frozen=gateway.freezeRun(Map.of(),List.of("fixture-consumer"));
        var job=jobs.saveAndFlush(PipelineJob.builder().name("fixture search").graphDefinition(Map.of()).build());
        var run=runs.saveAndFlush(PipelineRun.builder().jobId(job.getId()).status(PipelineRunStatus.RUNNING).jobConfigsSnapshot(frozen).graphDefinitionSnapshot(Map.of()).compiledPlanSnapshot(Map.of()).build());
        var task=tasks.saveAndFlush(PipelineTask.builder().jobId(job.getId()).runId(run.getId()).status("RUNNING").filePath("fixture.txt").inputContentHash("a".repeat(64)).build());return new WebSearchCapability.Context(run.getId(),task.getId(),"metadata.lookup");
    }
    @Test void publicSearchUsesFrozenPlanAndReusesCompletedEvidenceWithoutAnotherRequest(){
        var context=context();int before=searches.get();var capability=gateway.forConsumer("fixture-consumer");
        var result=capability.search("作品",context,WebSearchCapability.Cancellation.none());assertEquals("来自第三方的资料",result.results().get(0).description());int after=searches.get();assertTrue(after>before);
        searchRegistry.replaceAll(List.of(provider()),Map.of("generic-search","2.0.0"));
        assertEquals(result,capability.search("作品",context,WebSearchCapability.Cancellation.none()));assertEquals(after,searches.get());
        assertEquals(WebSearchCapabilityException.Code.UNCERTAIN,assertThrows(WebSearchCapabilityException.class,()->capability.search("另一个查询",context,WebSearchCapability.Cancellation.none())).code());
        assertEquals(after,searches.get());
        assertEquals(WebSearchCapabilityException.Code.CONFIGURATION,assertThrows(WebSearchCapabilityException.class,()->gateway.forConsumer("other-consumer").search("作品",context,WebSearchCapability.Cancellation.none())).code());
    }
    @Test void cancelledAndUncertainOperationsNeverSilentlySpendAgain(){
        var context=context();var capability=gateway.forConsumer("fixture-consumer");int before=searches.get();
        assertEquals(WebSearchCapabilityException.Code.CANCELLED,assertThrows(WebSearchCapabilityException.class,()->capability.search("作品",context,()->true)).code());assertEquals(before,searches.get());
        capability.search("作品",context,WebSearchCapability.Cancellation.none());int after=searches.get();
        jdbc.update("UPDATE pipeline_plugin_search_calls SET state='IN_FLIGHT',result=NULL WHERE task_id=?",context.taskId());
        assertEquals(WebSearchCapabilityException.Code.UNCERTAIN,assertThrows(WebSearchCapabilityException.class,()->capability.search("作品",context,WebSearchCapability.Cancellation.none())).code());assertEquals(after,searches.get());
    }
}
