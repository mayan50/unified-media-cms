package com.unifiedmedia.cms.plugin;

import com.unifiedmedia.cms.ai.AiCatalogService;
import com.unifiedmedia.cms.pipeline.spi.WebSearchException;
import com.unifiedmedia.cms.pipeline.spi.WebSearchProvider;
import com.unifiedmedia.cms.security.resolve.SecretFieldUpdate;
import com.unifiedmedia.cms.security.resolve.SecretUpdateAction;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.server.ResponseStatusException;
import java.sql.*;
import java.util.*;
import java.util.concurrent.atomic.AtomicInteger;
import static org.junit.jupiter.api.Assertions.*;

/** Real Flyway/PG/managed credentials/budget/dispatch; controlled providers, no real account calls. */
@SpringBootTest(webEnvironment=SpringBootTest.WebEnvironment.NONE)
@DirtiesContext(classMode=DirtiesContext.ClassMode.AFTER_CLASS)
class InternetMetadataIntegrationTest {
    static final String db="internet_metadata_it_"+UUID.randomUUID().toString().replace("-","").substring(0,10);
    static final String admin=System.getenv().getOrDefault("IT_ADMIN_URL","jdbc:postgresql://localhost:5432/postgres");
    static final String user=System.getenv().getOrDefault("IT_ADMIN_USERNAME",System.getProperty("user.name"));
    static final String password=System.getenv().getOrDefault("IT_ADMIN_PASSWORD","");
    static {
        try(var c=DriverManager.getConnection(admin,user,password);var s=c.createStatement()){s.execute("CREATE DATABASE "+db);}
        catch(Exception e){throw new IllegalStateException("Could not create isolated test database",e);}
        Runtime.getRuntime().addShutdownHook(new Thread(InternetMetadataIntegrationTest::cleanup));
    }
    static void cleanup(){try(var c=DriverManager.getConnection(admin,user,password);var s=c.createStatement()){s.execute("DROP DATABASE IF EXISTS "+db+" WITH (FORCE)");}catch(Exception ignored){}}
    @AfterAll static void after(){cleanup();}
    @DynamicPropertySource static void properties(DynamicPropertyRegistry p){
        p.add("spring.datasource.url",()->admin.replaceAll("/[^/]*$","/"+db));p.add("spring.datasource.username",()->user);p.add("spring.datasource.password",()->password);
        p.add("cms.security.secrets.master-key",()->Base64.getEncoder().encodeToString(new byte[32]));p.add("cms.metadata-cache.redis-host",()->"");
    }
    @Autowired InternetMetadataSettingsService settings;
    @Autowired InternetSearchService searches;
    @Autowired WebSearchSettingsService providerSettings;
    @Autowired WebSearchProviderRegistry registry;
    @Autowired JdbcTemplate jdbc;
    @Autowired AiCatalogService models;
    @Autowired InternetMetadataExtractionService extraction;
    @Autowired com.unifiedmedia.cms.product.OrganizerInternetService organizerInternet;
    @Autowired com.unifiedmedia.cms.product.ProductService products;
    @Autowired com.unifiedmedia.cms.repository.PipelineJobRepository jobs;
    @Autowired com.unifiedmedia.cms.repository.PipelineRunRepository runs;
    @Autowired com.unifiedmedia.cms.repository.PipelineTaskRepository tasks;
    @Autowired com.unifiedmedia.cms.product.InternetMetadataReviewService reviews;
    @Autowired com.unifiedmedia.cms.product.BookMetadataCheckpointStore metadataCheckpoints;
    @Autowired com.unifiedmedia.cms.service.SourceArbitrationCommandService sourceCommands;
    final AtomicInteger firstCalls=new AtomicInteger(),secondCalls=new AtomicInteger(),checks=new AtomicInteger();
    WebSearchException.Code failure;
    boolean empty;
    boolean malformedFirst;
    String resultText="蓝_汐";
    WebSearchProvider provider(String id,AtomicInteger calls){return new WebSearchProvider(){
        public String id(){return id;}
        public List<String> engines(){return List.of("fixture");}
        public boolean supportsConnectionCheck(){return true;}
        public AccountInfo checkConnection(byte[] key){checks.incrementAndGet();return null;}
        public List<Result> search(Query query,byte[] key){
            assertEquals("fixture-internet-key",new String(key,java.nio.charset.StandardCharsets.UTF_8));calls.incrementAndGet();
            if(id.equals("fixture-first")&&failure!=null)throw new WebSearchException(failure);
            if(id.equals("fixture-first")&&empty)return List.of();
            if(id.equals("fixture-first")&&malformedFirst)return List.of(new Result("Book","javascript:invalid",null,null));
            return List.of(new Result("贤妻良妇GL","https://example.org/book",resultText,List.of()));
        }
    };}
    @BeforeEach void setup(){
        jdbc.update("DELETE FROM internet_evidence_cache");
        registry.replaceAll(List.of(provider("fixture-first",firstCalls),provider("fixture-second",secondCalls)));
        jdbc.update("UPDATE internet_metadata_settings SET model_id=NULL,search_mode='SEQUENTIAL',providers='[]',revision=0");
        for(String id:List.of("fixture-first","fixture-second")) {
            jdbc.update("DELETE FROM web_search_budget WHERE provider=?",id);
            var key=new SecretFieldUpdate(SecretUpdateAction.REPLACE,"fixture-internet-key");
            var receipt=providerSettings.check(id,new WebSearchSettingsService.CheckRequest(key));
            providerSettings.save(id,new WebSearchSettingsService.Update("fixture",1,key,receipt.verificationToken()));
        }
        checks.set(0);firstCalls.set(0);secondCalls.set(0);failure=null;empty=false;malformedFirst=false;
        resultText="蓝_汐";jdbc.update("DELETE FROM app_settings WHERE setting_key='organizer_internet_supplement'");
    }
    @Test void repeatedOrganizerSearchUsesPersistentEvidenceWithoutSpendingAgain() {
        var frozen=providerSettings.freeze("fixture-first");
        var first=providerSettings.searchFrozen("fixture-first","same book",frozen);
        var second=providerSettings.searchFrozen("fixture-first","same book",frozen);
        assertEquals(first,second);assertEquals(1,firstCalls.get());
        assertEquals(1,jdbc.queryForObject("SELECT used FROM web_search_budget WHERE provider='fixture-first'",Integer.class));
        assertEquals(1,jdbc.queryForObject("SELECT count(*) FROM internet_evidence_cache",Integer.class));
        jdbc.update("UPDATE internet_evidence_cache SET expires_at=now()-interval '1 second'");
        assertThrows(WebSearchBudgetFailure.class,()->providerSettings.searchFrozen("fixture-first","same book",frozen));
        assertEquals(1,firstCalls.get());
    }
    @Test void organizerDefaultsSaveReopenAndInvalidEnableRollsBackWithoutCallingProviders(){
        assertFalse(organizerInternet.policy().enabled());assertEquals(List.of("summary","tags","categories"),organizerInternet.policy().requiredFields());
        var request=new LinkedHashMap<String,Object>();request.put("capabilities",Map.of());request.put("retries",2);request.put("exhausted","continue");
        request.put("internetSupplement",Map.of("enabled",false,"requiredFields",List.of("summary")));
        products.saveOrganizerSettings(request);assertEquals(List.of("summary"),organizerInternet.policy().requiredFields());
        request.put("internetSupplement",Map.of("enabled",true,"requiredFields",List.of("summary")));request.put("retries",7);
        assertThrows(IllegalArgumentException.class,()->products.saveOrganizerSettings(request));
        assertEquals(2,products.organizerSettings().get("retries"));assertFalse(organizerInternet.policy().enabled());
        assertEquals(0,firstCalls.get()+secondCalls.get()+checks.get());
    }
    @Test void singleRunInternetPlanFreezesOnlyItsOwnModelModeAndOrderWithoutSavingOrCallingProviders() throws Exception {
        UUID connection=UUID.randomUUID();
        jdbc.update("INSERT INTO ai_service_connections(id,name,protocol,base_url) VALUES (?,'fixture-once','openai','http://127.0.0.1:1/v1')",connection);
        jdbc.update("INSERT INTO ai_models(id,service_id,model_key,name) VALUES (?,?,'fixture-once','fixture-once')",UUID.randomUUID(),connection);
        var before=settings.configuration();
        var plan=new InternetMetadataExtractionService.Plan(new InternetMetadataSettingsService.ModelSelection(connection,"fixture-once"),InternetMetadataSettingsService.Mode.ALL,List.of(new InternetMetadataSettingsService.Choice("fixture-second",true),new InternetMetadataSettingsService.Choice("fixture-first",false)));
        var mapper=new com.fasterxml.jackson.databind.ObjectMapper();
        var frozen=organizerInternet.freezeRun(Map.of(com.unifiedmedia.cms.pipeline.payload.PipelineKeys.PRODUCT_OPTIONS,Map.of("internetSupplement",true),com.unifiedmedia.cms.product.OrganizerInternetService.PLAN,mapper.convertValue(plan,Map.class)));
        var snapshot=mapper.convertValue(frozen.get(com.unifiedmedia.cms.product.OrganizerInternetService.SNAPSHOT),com.unifiedmedia.cms.product.OrganizerInternetService.Snapshot.class);
        assertEquals(plan,snapshot.plan());assertEquals(Set.of("fixture-second"),snapshot.providers().keySet());
        assertEquals(before,settings.configuration());assertEquals(0,firstCalls.get()+secondCalls.get()+checks.get());
        assertThrows(IllegalArgumentException.class,()->new InternetMetadataExtractionService.Plan(plan.model(),plan.mode(),null));
    }
    @Test void organizerNodeUsesFrozenConnectionAndSearchKeysThenReplaysSavedSupplementWithoutSpending()throws Exception{
        var mapper=new com.fasterxml.jackson.databind.ObjectMapper();var modelCalls=new AtomicInteger();
        var modelRequest=new java.util.concurrent.atomic.AtomicReference<String>();
        var server=com.sun.net.httpserver.HttpServer.create(new java.net.InetSocketAddress("127.0.0.1",0),0);
        String extracted="""
            {"candidates":[{"fields":[{"name":"title","value":"贤妻良妇GL","evidence":[{"sourceId":"s1","quote":"贤妻良妇GL"}]},
            {"name":"author","value":"蓝_汐","evidence":[{"sourceId":"s1","quote":"蓝_汐"}]},
            {"name":"summary","value":"生活似水","evidence":[{"sourceId":"s1","quote":"生活似水"}]}]}]}
            """;
        server.createContext("/v1/chat/completions",exchange->{modelCalls.incrementAndGet();modelRequest.set(new String(exchange.getRequestBody().readAllBytes(),java.nio.charset.StandardCharsets.UTF_8));byte[] body=mapper.writeValueAsBytes(Map.of("choices",List.of(Map.of("message",Map.of("content",extracted),"finish_reason","stop"))));exchange.sendResponseHeaders(200,body.length);exchange.getResponseBody().write(body);exchange.close();});server.start();
        try{
            UUID connection=UUID.randomUUID(),model=UUID.randomUUID();
            jdbc.update("INSERT INTO ai_service_connections(id,name,protocol,base_url) VALUES (?,'fixture-frozen','openai',?)",connection,"http://127.0.0.1:"+server.getAddress().getPort()+"/v1");
            jdbc.update("INSERT INTO ai_models(id,service_id,model_key,name) VALUES (?,?,'fixture-model','fixture-model')",model,connection);
            settings.save(new InternetMetadataSettingsService.Configuration(0,model,InternetMetadataSettingsService.Mode.SEQUENTIAL,both()));
            var raw=organizerInternet.freezeRun(Map.of(com.unifiedmedia.cms.pipeline.payload.PipelineKeys.PRODUCT_OPTIONS,Map.of("internetSupplement",true,"internetSupplementFields",List.of("summary"))));
            assertEquals(0,modelCalls.get()+firstCalls.get()+checks.get());
            assertFalse(mapper.writeValueAsString(raw).contains("fixture-internet-key"));
            jdbc.update("UPDATE ai_service_connections SET base_url='http://127.0.0.1:1/v1' WHERE id=?",connection);
            providerSettings.save("fixture-first",new WebSearchSettingsService.Update("fixture",1,new SecretFieldUpdate(SecretUpdateAction.CLEAR,null)));
            resultText="<span>蓝_汐</span>&nbsp;<em>生活似水</em><script>不可用的脚本资料</script>";
            var job=jobs.saveAndFlush(com.unifiedmedia.cms.entity.PipelineJob.builder().name("fixture-internet").graphDefinition(Map.of()).build());
            var run=runs.saveAndFlush(com.unifiedmedia.cms.entity.PipelineRun.builder().jobId(job.getId()).graphDefinitionSnapshot(Map.of()).compiledPlanSnapshot(Map.of()).jobConfigsSnapshot(raw).build());
            var task=tasks.saveAndFlush(com.unifiedmedia.cms.entity.PipelineTask.builder().jobId(job.getId()).runId(run.getId()).filePath("fixture.txt").inputContentHash("a".repeat(64)).build());
            var draft=new com.unifiedmedia.cms.pipeline.core.AssetDraft();
            var detail=new com.unifiedmedia.cms.pipeline.core.BookDetailDraft();
            var seed=new com.unifiedmedia.cms.pipeline.core.EnrichmentResult("fixture",Map.of("title",com.unifiedmedia.cms.pipeline.core.FieldValue.of("贤妻良妇GL",com.unifiedmedia.cms.pipeline.core.Confidence.HIGH),"author",com.unifiedmedia.cms.pipeline.core.FieldValue.of("蓝_汐",com.unifiedmedia.cms.pipeline.core.Confidence.HIGH)));
            var stage=new com.unifiedmedia.cms.product.BookInternetStage(organizerInternet);
            var matched=new com.unifiedmedia.cms.product.BookInternetStage.Input(run.getId(),task.getId(),true,false,true,draft,detail,List.of(seed));
            assertEquals(com.unifiedmedia.cms.product.BookInternetStage.Status.SOURCE_MATCHED,stage.execute(matched,()->{}).status());
            assertEquals(0,modelCalls.get()+firstCalls.get()+secondCalls.get());
            assertEquals(0,jdbc.queryForObject("SELECT count(*) FROM pipeline_internet_supplements WHERE task_id=?",Integer.class,task.getId()));
            var input=new com.unifiedmedia.cms.product.BookInternetStage.Input(run.getId(),task.getId(),true,false,false,draft,detail,List.of(seed));
            var patch=stage.execute(input,()->{}).patch();
            assertEquals(Set.of("summary"),patch.fields().keySet());assertEquals("生活似水",patch.fields().get("summary").value());
            assertTrue(modelRequest.get().contains("蓝_汐 生活似水"));
            assertFalse(modelRequest.get().contains("<span>"));assertFalse(modelRequest.get().contains("不可用的脚本资料"));
            stage.execute(input,()->{});assertEquals(1,firstCalls.get());assertEquals(0,secondCalls.get());assertEquals(1,modelCalls.get());
            registry.replaceAll(List.of(provider("fixture-first",firstCalls),provider("fixture-second",secondCalls)),Map.of("fixture-first","2.0.0","fixture-second","2.0.0"));
            stage.execute(input,()->{});assertEquals(1,firstCalls.get());assertEquals(0,secondCalls.get());assertEquals(1,modelCalls.get());
            assertThrows(IllegalStateException.class,()->organizerInternet.supplement(run.getId(),task.getId(),new InternetEvidenceExtractor.Identity("另一个书名","蓝_汐"),new com.unifiedmedia.cms.pipeline.core.MetadataSupplementPolicy(true,List.of("summary")),Map.of("title","另一个书名"),Set.of()));
            assertEquals(1,modelCalls.get());assertEquals(1,firstCalls.get());
            assertEquals("COMPLETED",jdbc.queryForObject("SELECT state FROM pipeline_internet_supplements WHERE task_id=?",String.class,task.getId()));
            var resolved=com.unifiedmedia.cms.product.BookMetadataResolution.resolve(List.of(seed,patch),draft,detail,List.of(),false);
            assertEquals("生活似水",resolved.metadata().fields().get("summary").value());
            jdbc.update("UPDATE pipeline_internet_supplements SET state='IN_FLIGHT',result=NULL WHERE task_id=?",task.getId());
            draft.getPendingTagNames().add("标签");
            draft.getPendingCategoryNames().add("分类");
            stage.execute(input,()->{}); // Complete draft short-circuits even when the old request has uncertain state.
            draft.setSummaryDirect(null);
            assertThrows(IllegalStateException.class,()->stage.execute(input,()->{}));assertEquals(1,modelCalls.get());assertEquals(1,firstCalls.get());
        }finally{server.stop(0);}
    }
    List<InternetMetadataSettingsService.Choice> both(){return List.of(new InternetMetadataSettingsService.Choice("fixture-first",true),new InternetMetadataSettingsService.Choice("fixture-second",true));}
    UUID pendingReview()throws Exception{
        var job=jobs.saveAndFlush(com.unifiedmedia.cms.entity.PipelineJob.builder().name("review-"+UUID.randomUUID()).graphDefinition(Map.of()).build());
        // This command-only fixture never executes a plan; mark fixed-workflow ownership, not a retired graph run.
        var run=runs.saveAndFlush(com.unifiedmedia.cms.entity.PipelineRun.builder().jobId(job.getId()).bookPlan(Map.of("fixture",true)).build());
        var task=tasks.saveAndFlush(com.unifiedmedia.cms.entity.PipelineTask.builder().jobId(job.getId()).runId(run.getId()).filePath("fixture.txt").inputContentHash("a".repeat(64)).build());
        var evidence=new InternetEvidenceExtractor.Evidence("s1","https://example.org/book","Book Author Summary");
        var candidate=new InternetEvidenceExtractor.Candidate(Map.of("title",new InternetEvidenceExtractor.Finding("Book",List.of(evidence)),"summary",new InternetEvidenceExtractor.Finding("Summary",List.of(evidence))));
        var report=new InternetEvidenceExtractor.Report(InternetEvidenceExtractor.Status.NEEDS_REVIEW,List.of(candidate),null,"FIELD_CONFLICT",Set.of("summary"),List.of(candidate),1,0,0,null);
        var result=new InternetMetadataExtractionService.Supplement(new InternetMetadataExtractionService.Result(report,List.of(),List.of(),null),new com.unifiedmedia.cms.pipeline.core.EnrichmentResult("internet-metadata",Map.of()));
        jdbc.update("INSERT INTO pipeline_internet_supplements(task_id,input_fingerprint,state,result,input_hash,review_pending,review_existing) VALUES (?,?,'COMPLETED',CAST(? AS jsonb),?,true,'{}')",task.getId(),"b".repeat(64),new com.fasterxml.jackson.databind.ObjectMapper().writeValueAsString(result),"a".repeat(64));
        sourceCommands.recordPendingAndSuspend(task.getId(),run.getId(),"internet-metadata","互联网候选需要确认");return task.getId();
    }
    @Test void completedInternetChoiceDoesNotRequireAnUnrelatedMetadataProviderCheckpoint()throws Exception{
        for(boolean skip:List.of(true,false)) {
            UUID id=pendingReview();var view=reviews.pending(id).orElseThrow();
            var runId=reviews.decide(id,new com.unifiedmedia.cms.product.InternetMetadataReviewService.Decision(
                    view.decisionId(),view.fingerprint(),skip?null:0,skip));
            assertTrue(metadataCheckpoints.decisionResume(new com.unifiedmedia.cms.product.BookMetadataStage.RecoveryScope(
                    runId,id,"a".repeat(64),"c".repeat(64))).isEmpty());
            assertEquals(skip?"SKIPPED":"RESOLVED",jdbc.queryForObject("SELECT status FROM pipeline_source_arbitrations WHERE task_id=?",String.class,id));
        }
        assertEquals(0,firstCalls.get()+secondCalls.get());
    }
    @Test void internetReviewRejectsStaleDecisionsInvalidIndicesChangedInputsAndCancellation()throws Exception{
        UUID id=pendingReview();var view=reviews.pending(id).orElseThrow();
        var valid=new com.unifiedmedia.cms.product.InternetMetadataReviewService.Decision(view.decisionId(),view.fingerprint(),0,false);
        assertThrows(IllegalStateException.class,()->reviews.decide(id,new com.unifiedmedia.cms.product.InternetMetadataReviewService.Decision(UUID.randomUUID(),view.fingerprint(),0,false)));
        assertThrows(IllegalStateException.class,()->reviews.decide(id,new com.unifiedmedia.cms.product.InternetMetadataReviewService.Decision(view.decisionId(),"c".repeat(64),0,false)));
        assertThrows(IllegalArgumentException.class,()->reviews.decide(id,new com.unifiedmedia.cms.product.InternetMetadataReviewService.Decision(view.decisionId(),view.fingerprint(),7,false)));
        assertThrows(IllegalArgumentException.class,()->reviews.decide(id,new com.unifiedmedia.cms.product.InternetMetadataReviewService.Decision(view.decisionId(),view.fingerprint(),0,true)));
        jdbc.update("UPDATE pipeline_tasks SET input_content_hash=? WHERE id=?","d".repeat(64),id);
        assertTrue(reviews.pending(id).isEmpty());assertThrows(IllegalStateException.class,()->reviews.decide(id,valid));
        jdbc.update("UPDATE pipeline_tasks SET input_content_hash=? WHERE id=?","a".repeat(64),id);
        jdbc.update("UPDATE pipeline_runs SET status='CANCELLING' WHERE id=(SELECT run_id FROM pipeline_tasks WHERE id=?)",id);
        assertThrows(IllegalStateException.class,()->reviews.decide(id,valid));
        assertEquals(1,jdbc.queryForObject("SELECT count(*) FROM pipeline_source_arbitrations WHERE task_id=? AND status='PENDING'",Integer.class,id));
        assertNull(jdbc.queryForObject("SELECT review_patch FROM pipeline_internet_supplements WHERE task_id=?",String.class,id));
        assertEquals(0,firstCalls.get()+secondCalls.get());
    }
    @Test void concurrentInternetReviewCanCommitOnlyOnceAndNeverCallsProviders()throws Exception{
        UUID id=pendingReview();var view=reviews.pending(id).orElseThrow();
        var command=new com.unifiedmedia.cms.product.InternetMetadataReviewService.Decision(view.decisionId(),view.fingerprint(),0,false);
        var pool=java.util.concurrent.Executors.newFixedThreadPool(2);var gate=new java.util.concurrent.CountDownLatch(1);
        try{
            var calls=new ArrayList<java.util.concurrent.Future<Boolean>>();
            for(int i=0;i<2;i++)calls.add(pool.submit(()->{gate.await();try{reviews.decide(id,command);return true;}catch(IllegalStateException alreadyDecided){return false;}}));
            gate.countDown();int successes=0;for(var call:calls)if(call.get(10,java.util.concurrent.TimeUnit.SECONDS))successes++;
            assertEquals(1,successes);assertTrue(reviews.pending(id).isEmpty());
            assertEquals("RESOLVED",jdbc.queryForObject("SELECT status FROM pipeline_source_arbitrations WHERE task_id=?",String.class,id));
            assertNotNull(jdbc.queryForObject("SELECT review_patch FROM pipeline_internet_supplements WHERE task_id=?",String.class,id));
            assertEquals(0,firstCalls.get()+secondCalls.get());
        }finally{pool.shutdownNow();}
    }
    @Test void loweringGlobalRequestLimitStillGuardsPreviouslyFrozenRuns(){
        providerSettings.save("fixture-first",new WebSearchSettingsService.Update("fixture",10,new SecretFieldUpdate(SecretUpdateAction.KEEP,null)));
        var frozen=providerSettings.freeze("fixture-first");
        providerSettings.save("fixture-first",new WebSearchSettingsService.Update("fixture",1,new SecretFieldUpdate(SecretUpdateAction.KEEP,null)));
        providerSettings.searchFrozen("fixture-first","book",frozen);
        assertThrows(WebSearchBudgetFailure.class,()->providerSettings.searchFrozen("fixture-first","another book",frozen));
        assertEquals(1,firstCalls.get());assertEquals(1,providerSettings.view("fixture-first").used());
    }
    @Test void newProviderDeclaresDefaultsAndJoinsExistingConfigurationAndDispatchWithoutBrandBranches(){
        var calls=new AtomicInteger();
        var third=new WebSearchProvider(){
            public String id(){return "new-search-service";}public List<String> engines(){return List.of("new-engine");}
            public Integer defaultMonthlyRequestLimit(){return 37;}
            public boolean supportsConnectionCheck(){return true;}public boolean connectionCheckConsumesSearch(){return true;}
            public AccountInfo checkConnection(byte[] key){calls.incrementAndGet();return null;}
            public List<Result> search(Query query,byte[] key){calls.incrementAndGet();assertEquals("new-engine",query.engine());return List.of(new Result("Book","https://example.org/new","Author",List.of()));}
        };
        registry.replaceAll(List.of(third));
        var initial=providerSettings.view(third.id());assertEquals(37,initial.monthlyRequestLimit());assertTrue(initial.connectionCheckConsumesSearch());
        assertTrue(settings.view().configuration().providers().stream().anyMatch(p->p.providerId().equals(third.id())&&!p.enabled()));
        var key=new SecretFieldUpdate(SecretUpdateAction.REPLACE,"fixture-third-key");
        assertThrows(ResponseStatusException.class,()->providerSettings.check(third.id(),new WebSearchSettingsService.CheckRequest(key,false)));assertEquals(0,calls.get());
        var receipt=providerSettings.check(third.id(),new WebSearchSettingsService.CheckRequest(key,true));
        providerSettings.save(third.id(),new WebSearchSettingsService.Update("new-engine",37,key,receipt.verificationToken()));
        var choices=List.of(new InternetMetadataSettingsService.Choice(third.id(),true));
        settings.save(new InternetMetadataSettingsService.Configuration(0,null,InternetMetadataSettingsService.Mode.SEQUENTIAL,choices));
        assertEquals(1,calls.get());
        assertEquals("FOUND",searches.search("Book",settings.configuration().mode(),settings.configuration().providers()).attempts().get(0).status());
        assertEquals(2,calls.get());assertEquals(2,providerSettings.view(third.id()).used());
    }
    @Test void providerVersionDriftFailsTheFrozenPlanBeforeAnyAccountIsContacted(){
        var providers=List.of(provider("fixture-first",firstCalls),provider("fixture-second",secondCalls));
        registry.replaceAll(providers,Map.of("fixture-first","1.0.0","fixture-second","1.0.0"));
        var frozen=Map.of("fixture-first",providerSettings.freeze("fixture-first"),"fixture-second",providerSettings.freeze("fixture-second"));
        registry.replaceAll(providers,Map.of("fixture-first","1.0.0","fixture-second","2.0.0"));
        var failure=assertThrows(ResponseStatusException.class,()->searches.search("Book",InternetMetadataSettingsService.Mode.ALL,both(),frozen));
        assertEquals(409,failure.getStatusCode().value());assertTrue(failure.getReason().contains("重新发起"));
        assertEquals(0,firstCalls.get()+secondCalls.get()+checks.get());
        assertEquals(0,providerSettings.view("fixture-first").used());assertEquals(0,providerSettings.view("fixture-second").used());
    }
    @Test void savedPlanUsesExistingSecretsAndLocalQuotaFallbackWithoutExtraRequest(){
        var initial=settings.view();assertEquals(InternetMetadataSettingsService.Mode.SEQUENTIAL,initial.configuration().mode());
        assertTrue(initial.configuration().providers().stream().noneMatch(InternetMetadataSettingsService.Choice::enabled));
        settings.save(new InternetMetadataSettingsService.Configuration(0,null,InternetMetadataSettingsService.Mode.SEQUENTIAL,both()));
        assertEquals(0,firstCalls.get()+secondCalls.get()+checks.get());
        var reloaded=settings.configuration();assertEquals(both(),reloaded.providers());
        assertEquals("FOUND",searches.search("book",reloaded.mode(),reloaded.providers()).attempts().get(0).status());
        assertEquals(1,firstCalls.get());assertEquals(0,secondCalls.get());
        var outcome=searches.search("different book",reloaded.mode(),reloaded.providers());
        assertEquals(List.of("LOCAL_LIMIT","FOUND"),outcome.attempts().stream().map(InternetSearchService.Attempt::status).toList());
        assertEquals(1,firstCalls.get());assertEquals(1,secondCalls.get());assertEquals(1,providerSettings.view("fixture-first").used());
        assertTrue(providerSettings.view("fixture-first").keyConfigured());
    }
    @Test void savedSearchPlanAndPublicAiGatewayProduceGroundedPreviewWithoutAdoptingOrWritingConfiguration()throws Exception{
        var modelCalls=new AtomicInteger();var server=com.sun.net.httpserver.HttpServer.create(new java.net.InetSocketAddress("127.0.0.1",0),0);
        var mapper=new com.fasterxml.jackson.databind.ObjectMapper();
        String extracted=mapper.writeValueAsString(Map.of("candidates",List.of(Map.of("fields",List.of(
                Map.of("name","title","value","贤妻良妇GL","evidence",List.of(Map.of("sourceId","s1","quote","贤妻良妇GL"))),
                Map.of("name","author","value","蓝_汐","evidence",List.of(Map.of("sourceId","s1","quote","蓝_汐"))))))));
        server.createContext("/v1/chat/completions",exchange->{
            modelCalls.incrementAndGet();var request=mapper.readTree(exchange.getRequestBody());assertEquals("fixture-extract",request.path("model").asText());
            byte[] data=mapper.writeValueAsBytes(Map.of("choices",List.of(Map.of("message",Map.of("content",extracted),"finish_reason","stop")),"usage",Map.of("total_tokens",42)));
            exchange.sendResponseHeaders(200,data.length);exchange.getResponseBody().write(data);exchange.close();
        });server.start();
        try{
            UUID connection=UUID.randomUUID(),model=UUID.randomUUID();
            jdbc.update("INSERT INTO ai_service_connections(id,name,protocol,base_url) VALUES (?,'fixture-extract-service','openai',?)",connection,"http://127.0.0.1:"+server.getAddress().getPort()+"/v1");
            jdbc.update("INSERT INTO ai_models(id,service_id,model_key,name,context_window,max_output_tokens) VALUES (?,?,'fixture-extract','fixture-extract',16384,2048)",model,connection);
            settings.save(new InternetMetadataSettingsService.Configuration(0,model,InternetMetadataSettingsService.Mode.SEQUENTIAL,both()));
            var plan=extraction.savedPlan();int revision=settings.configuration().revision();Integer assets=jdbc.queryForObject("SELECT count(*) FROM assets",Integer.class);
            var controller=new InternetExtractionController(extraction);
            assertThrows(ResponseStatusException.class,()->controller.preview(new InternetExtractionController.Preview("贤妻良妇GL","蓝_汐",plan,false)));
            assertEquals(0,modelCalls.get()+firstCalls.get()+secondCalls.get());
            var result=controller.preview(new InternetExtractionController.Preview("贤妻良妇GL","蓝_汐",plan,true));
            assertEquals(InternetEvidenceExtractor.Status.MATCHED,result.extraction().status());assertEquals("蓝_汐",result.extraction().patch().fields().get("author").value());
            assertEquals("https://example.org/book",result.extraction().patch().fields().get("title").sourceUrl());assertEquals(84L,result.extraction().usage().totalTokens());
            assertEquals(1,firstCalls.get());assertEquals(1,secondCalls.get());assertEquals(2,modelCalls.get());
            assertEquals(revision,settings.configuration().revision());assertEquals(assets,jdbc.queryForObject("SELECT count(*) FROM assets",Integer.class));
            assertEquals(1,providerSettings.view("fixture-first").used());
        }finally{server.stop(0);}
    }
    @Test void missingModelAndCancellationFailBeforeSearchOrInference(){
        var context=new com.unifiedmedia.cms.pipeline.spi.AiCapability.Context(null,null,"metadata.preview");
        var identity=new InternetEvidenceExtractor.Identity("Book","Author");
        var plan=new InternetMetadataExtractionService.Plan(null,InternetMetadataSettingsService.Mode.SEQUENTIAL,both());
        assertThrows(com.unifiedmedia.cms.pipeline.spi.AiCapabilityException.class,()->extraction.extract(identity,plan,context,com.unifiedmedia.cms.pipeline.spi.AiCapability.Cancellation.none()));
        assertThrows(com.unifiedmedia.cms.pipeline.spi.AiCapabilityException.class,()->extraction.extract(identity,plan,context,()->true));
        assertEquals(0,firstCalls.get()+secondCalls.get()+checks.get());
    }
    @Test void malformedProviderOutputStopsSequentialSpendingButAllModeRetainsOtherResults(){
        malformedFirst=true;
        var sequential=searches.search("book",InternetMetadataSettingsService.Mode.SEQUENTIAL,both());
        assertEquals(List.of("INVALID_RESPONSE"),sequential.attempts().stream().map(InternetSearchService.Attempt::status).toList());
        assertTrue(sequential.results().isEmpty());assertEquals(0,secondCalls.get());
        providerSettings.save("fixture-first",new WebSearchSettingsService.Update("fixture",10,new SecretFieldUpdate(SecretUpdateAction.KEEP,null)));
        var all=searches.search("book",InternetMetadataSettingsService.Mode.ALL,both());
        assertEquals(List.of("INVALID_RESPONSE","FOUND"),all.attempts().stream().map(InternetSearchService.Attempt::status).toList());
        assertEquals(1,all.results().size());assertEquals(List.of("fixture-second"),all.results().get(0).providerIds());
        assertEquals(2,firstCalls.get());assertEquals(1,secondCalls.get());
    }
    @Test void providerQuotaEmptyAndAllModeAreRealDispatchAndPersistentAccounting(){
        failure=WebSearchException.Code.QUOTA;
        assertEquals(List.of("QUOTA","FOUND"),searches.search("book",InternetMetadataSettingsService.Mode.SEQUENTIAL,both()).attempts().stream().map(InternetSearchService.Attempt::status).toList());
        assertEquals(1,providerSettings.view("fixture-first").used());
        setup();empty=true;
        assertEquals(List.of("EMPTY","FOUND"),searches.search("book",InternetMetadataSettingsService.Mode.SEQUENTIAL,both()).attempts().stream().map(InternetSearchService.Attempt::status).toList());
        setup();var combined=searches.search("book",InternetMetadataSettingsService.Mode.ALL,both());
        assertEquals(1,combined.results().size());assertEquals(List.of("fixture-first","fixture-second"),combined.results().get(0).providerIds());
        assertEquals(1,firstCalls.get());assertEquals(1,secondCalls.get());
    }
    @Test void modelReferenceProtectsDeletionAndStaleOrInvalidPlansDoNotWriteOrCall(){
        UUID connection=UUID.randomUUID(),model=UUID.randomUUID();
        jdbc.update("INSERT INTO ai_service_connections(id,name,protocol,base_url) VALUES (?,'fixture-model-service','openai','http://127.0.0.1:1/v1')",connection);
        jdbc.update("INSERT INTO ai_models(id,service_id,model_key,name) VALUES (?,?,'fixture-model','fixture-model')",model,connection);
        var saved=settings.save(new InternetMetadataSettingsService.Configuration(0,model,InternetMetadataSettingsService.Mode.ALL,both()));
        assertEquals(model,settings.configuration().modelId());
        assertThrows(ResponseStatusException.class,()->models.delete(connection));
        assertThrows(ResponseStatusException.class,()->settings.save(new InternetMetadataSettingsService.Configuration(0,null,InternetMetadataSettingsService.Mode.SEQUENTIAL,both())));
        assertEquals(model,settings.configuration().modelId());
        assertThrows(ResponseStatusException.class,()->settings.save(new InternetMetadataSettingsService.Configuration(1,null,InternetMetadataSettingsService.Mode.ALL,List.of(both().get(0),both().get(0)))));
        assertThrows(ResponseStatusException.class,()->settings.save(new InternetMetadataSettingsService.Configuration(1,UUID.randomUUID(),InternetMetadataSettingsService.Mode.ALL,both())));
        assertEquals(0,firstCalls.get()+secondCalls.get()+checks.get());
        settings.save(new InternetMetadataSettingsService.Configuration(saved.configuration().revision(),null,InternetMetadataSettingsService.Mode.ALL,both()));
        assertDoesNotThrow(()->models.delete(connection));
    }
    @Test void missingKeyPreflightAndAuthFailureNeverSpendTheNextAccount(){
        failure=WebSearchException.Code.AUTH;
        assertEquals(List.of("AUTH"),searches.search("book",InternetMetadataSettingsService.Mode.SEQUENTIAL,both()).attempts().stream().map(InternetSearchService.Attempt::status).toList());
        assertEquals(0,secondCalls.get());
        providerSettings.save("fixture-second",new WebSearchSettingsService.Update("fixture",1,new SecretFieldUpdate(SecretUpdateAction.CLEAR,null)));
        assertThrows(ResponseStatusException.class,()->searches.search("book",InternetMetadataSettingsService.Mode.ALL,both()));
        assertEquals(1,firstCalls.get());assertEquals(0,secondCalls.get());
    }
    @Test void completeCachedCatalogCanBeSelectedWithoutChangingTestModelOrCallingProvider(){
        UUID connection=UUID.randomUUID();
        jdbc.update("INSERT INTO ai_service_connections(id,name,protocol,base_url,selected_model_key,model_catalog) VALUES (?,'cached-service','openai','http://127.0.0.1:1/v1','test-only',CAST(? AS jsonb))",connection,
                "{\"models\":[\"test-only\",\"feature-model\",\"another-model\"],\"modelDetails\":{\"feature-model\":{\"contextWindow\":32768,\"maxOutputTokens\":4096}},\"fetchedAt\":\"2026-10-16T00:00:00Z\"}");
        var selection=new InternetMetadataSettingsService.ModelSelection(connection,"feature-model");
        var saved=settings.save(new InternetMetadataSettingsService.Configuration(0,null,InternetMetadataSettingsService.Mode.SEQUENTIAL,List.of(),selection));
        assertNotNull(saved.configuration().modelId());
        assertEquals(selection,settings.configuration().modelSelection());
        assertEquals(32768,jdbc.queryForObject("SELECT context_window FROM ai_models WHERE id=?",Integer.class,saved.configuration().modelId()));
        assertEquals("test-only",jdbc.queryForObject("SELECT selected_model_key FROM ai_service_connections WHERE id=?",String.class,connection));
        var again=settings.save(new InternetMetadataSettingsService.Configuration(1,null,InternetMetadataSettingsService.Mode.SEQUENTIAL,List.of(),selection));
        assertEquals(saved.configuration().modelId(),again.configuration().modelId());
        assertThrows(ResponseStatusException.class,()->models.delete(connection));
        assertThrows(ResponseStatusException.class,()->settings.save(new InternetMetadataSettingsService.Configuration(0,null,InternetMetadataSettingsService.Mode.SEQUENTIAL,List.of(),new InternetMetadataSettingsService.ModelSelection(connection,"another-model"))));
        assertEquals(0,jdbc.queryForObject("SELECT count(*) FROM ai_models WHERE service_id=? AND model_key='another-model'",Integer.class,connection));
        assertThrows(ResponseStatusException.class,()->settings.save(new InternetMetadataSettingsService.Configuration(2,null,InternetMetadataSettingsService.Mode.SEQUENTIAL,List.of(),new InternetMetadataSettingsService.ModelSelection(connection,"invented-model"))));
        assertEquals(selection,settings.configuration().modelSelection());
        assertEquals(0,firstCalls.get()+secondCalls.get()+checks.get());
        settings.save(new InternetMetadataSettingsService.Configuration(2,null,InternetMetadataSettingsService.Mode.SEQUENTIAL,List.of()));
        models.delete(connection);
    }
}
