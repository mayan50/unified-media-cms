package com.unifiedmedia.cms.ai;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpServer;
import com.unifiedmedia.cms.pipeline.spi.AiCapability;
import com.unifiedmedia.cms.pipeline.spi.AiCapabilityException;
import com.unifiedmedia.cms.security.resolve.SecretConfigWriteService;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.sql.DriverManager;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;
import static org.junit.jupiter.api.Assertions.*;

/** Actual Flyway/PG/managed secrets/HTTP, all providers are loopback fixtures. */
@SpringBootTest(webEnvironment=SpringBootTest.WebEnvironment.NONE)
@DirtiesContext(classMode=DirtiesContext.ClassMode.AFTER_CLASS)
class AiCapabilityIntegrationTest {
    static final String db="ai_capability_it_"+UUID.randomUUID().toString().replace("-","").substring(0,10);
    static final String admin=System.getenv().getOrDefault("IT_ADMIN_URL","jdbc:postgresql://localhost:5432/postgres");
    static final String user=System.getenv().getOrDefault("IT_ADMIN_USERNAME",System.getProperty("user.name"));
    static final String password=System.getenv().getOrDefault("IT_ADMIN_PASSWORD","");
    static {
        try(var c=DriverManager.getConnection(admin,user,password);var s=c.createStatement()){s.execute("CREATE DATABASE "+db);}
        catch(Exception e){throw new IllegalStateException("Could not create isolated test database",e);}
        Runtime.getRuntime().addShutdownHook(new Thread(AiCapabilityIntegrationTest::cleanup));
    }
    static void cleanup(){try(var c=DriverManager.getConnection(admin,user,password);var s=c.createStatement()){s.execute("DROP DATABASE IF EXISTS "+db+" WITH (FORCE)");}catch(Exception ignored){}}
    @AfterAll static void after(){cleanup();}
    @DynamicPropertySource static void properties(DynamicPropertyRegistry p){
        p.add("spring.datasource.url",()->admin.replaceAll("/[^/]*$","/"+db));p.add("spring.datasource.username",()->user);p.add("spring.datasource.password",()->password);
        p.add("cms.security.secrets.master-key",()->Base64.getEncoder().encodeToString(new byte[32]));p.add("cms.metadata-cache.redis-host",()->"");
    }
    @Autowired AiCapabilityService service;
    @Autowired JdbcTemplate jdbc;
    @Autowired SecretConfigWriteService writer;
    @Autowired ObjectMapper mapper;
    @Autowired AiMetadataMemoService metadataMemo;
    @Autowired com.unifiedmedia.cms.repository.PipelineJobRepository jobs;
    @Autowired com.unifiedmedia.cms.repository.PipelineRunRepository runs;
    @Autowired com.unifiedmedia.cms.repository.PipelineTaskRepository tasks;
    HttpServer server;
    UUID connection,model;
    AiCapability gateway;
    final AtomicInteger calls=new AtomicInteger(),status=new AtomicInteger(200);
    final AtomicReference<String> response=new AtomicReference<>(),requestBody=new AtomicReference<>(),auth=new AtomicReference<>();
    @BeforeEach void setup() throws Exception {
        server=HttpServer.create(new InetSocketAddress("127.0.0.1",0),0);
        server.createContext("/v1/chat/completions",exchange->{
            calls.incrementAndGet();auth.set(exchange.getRequestHeaders().getFirst("Authorization"));
            requestBody.set(new String(exchange.getRequestBody().readAllBytes(),StandardCharsets.UTF_8));
            byte[] body=response.get().getBytes(StandardCharsets.UTF_8);exchange.sendResponseHeaders(status.get(),body.length);exchange.getResponseBody().write(body);exchange.close();
        });server.start();
        connection=UUID.randomUUID();model=UUID.randomUUID();calls.set(0);status.set(200);
        response.set("{\"choices\":[{\"message\":{\"content\":\"{\\\"title\\\":\\\"test\\\"}\"},\"finish_reason\":\"stop\"}],\"usage\":{\"prompt_tokens\":12,\"completion_tokens\":7,\"total_tokens\":19}}");
        jdbc.update("INSERT INTO ai_service_connections(id,name,protocol,base_url,api_key,model_catalog) VALUES (?,'fixture-service','openai',?,CAST(? AS jsonb),CAST(? AS jsonb))",connection,
                "http://127.0.0.1:"+server.getAddress().getPort()+"/v1",mapper.writeValueAsString(writer.protectForPersistence("fixture-only-key")),
                "{\"models\":[\"fixture-model\",\"catalog-only\"],\"modelDetails\":{},\"fetchedAt\":\"2026-10-16T00:00:00Z\"}");
        jdbc.update("INSERT INTO ai_models(id,service_id,model_key,name,context_window,max_output_tokens,capabilities) VALUES (?,?,'fixture-model','Fixture',8192,1024,'[\"structured_output\"]')",model,connection);
        gateway=service.forConsumer("fixture-plugin");
    }
    @AfterEach void stop(){server.stop(0);}
    AiCapability.ModelRef ref(){return new AiCapability.ModelRef(connection,"fixture-model");}
    AiCapability.Context context(){return new AiCapability.Context(null,null,"metadata.extract");}
    AiCapability.Request request(){return new AiCapability.Request(List.of(new AiCapability.Message(AiCapability.Role.USER,"Return JSON for the supplied evidence.")),128,AiCapability.Output.JSON_OBJECT);}
    @Test void metadataMemoRetainsAliasesAndTaglineAcrossResumeWithoutCallingAgain() {
        var job=jobs.saveAndFlush(com.unifiedmedia.cms.entity.PipelineJob.builder().name("memo-"+UUID.randomUUID()).graphDefinition(Map.of()).build());
        var run=runs.saveAndFlush(com.unifiedmedia.cms.entity.PipelineRun.builder().jobId(job.getId()).bookPlan(Map.of("fixture",true)).build());
        var task=tasks.saveAndFlush(com.unifiedmedia.cms.entity.PipelineTask.builder().jobId(job.getId()).runId(run.getId())
                .filePath("fixture.txt").inputContentHash("a".repeat(64)).build());
        var context=new AiCapability.Context(run.getId(),task.getId(),"book-identity");
        var fields=Map.of("title",com.unifiedmedia.cms.pipeline.core.FieldValue.of("主名",com.unifiedmedia.cms.pipeline.core.Confidence.MEDIUM),
                "aliases",com.unifiedmedia.cms.pipeline.core.FieldValue.of(List.of("原名"),com.unifiedmedia.cms.pipeline.core.Confidence.MEDIUM),
                "tagline",com.unifiedmedia.cms.pipeline.core.FieldValue.of("人物甲 × 人物乙",com.unifiedmedia.cms.pipeline.core.Confidence.MEDIUM));
        var memo=metadataMemo.forConsumer("book-metadata");
        var saved=memo.once(context,"b".repeat(64),"c".repeat(64),()->new com.unifiedmedia.cms.pipeline.core.EnrichmentResult("basic_metadata_model",fields));
        var replay=memo.once(context,"b".repeat(64),"c".repeat(64),()->{throw new AssertionError("A saved model answer must not run again");});
        assertEquals(fields,saved.fields());assertEquals(saved,replay);
        assertEquals("COMPLETED",jdbc.queryForObject("SELECT state FROM pipeline_ai_metadata WHERE task_id=?",String.class,task.getId()));
    }
    @Test void fakeTaskOrPartialExecutionContextCannotUseCurrentLiveConfiguration(){
        for(var context:List.of(new AiCapability.Context(UUID.randomUUID(),UUID.randomUUID(),"book.analysis"),new AiCapability.Context(null,UUID.randomUUID(),"book.analysis")))
            assertEquals(AiCapabilityException.Code.CONFIGURATION,assertThrows(AiCapabilityException.class,()->gateway.open(ref(),context)).code());
        assertEquals(0,calls.get());
    }
    @Test void cachedDirectoryIncludesUnselectedModelsWithoutCallingOrPersisting() {
        var listed=gateway.models().stream().filter(m->m.ref().serviceId().equals(connection)).toList();
        assertEquals(2,listed.size());assertTrue(listed.stream().anyMatch(m->m.ref().modelKey().equals("catalog-only")));
        assertFalse(listed.toString().contains("fixture-only-key"));assertEquals(0,calls.get());
        assertEquals(1,jdbc.queryForObject("SELECT count(*) FROM ai_models WHERE service_id=?",Integer.class,connection));
    }
    @Test void sessionFreezesEndpointCredentialAndParametersAndCallsOnce() throws Exception {
        try(var session=gateway.open(ref(),context())){
            jdbc.update("UPDATE ai_service_connections SET base_url='http://127.0.0.1:1/v1',api_key=NULL WHERE id=?",connection);
            jdbc.update("UPDATE ai_models SET max_output_tokens=1 WHERE id=?",model);
            var result=session.complete(request(),AiCapability.Cancellation.none());
            assertEquals("{\"title\":\"test\"}",result.text());assertEquals(19L,result.usage().totalTokens());assertEquals("stop",result.finishReason());
            assertEquals("Bearer fixture-only-key",auth.get());assertEquals(1,calls.get());
            var sent=mapper.readTree(requestBody.get());assertEquals(128,sent.path("max_tokens").intValue());
            assertEquals("json_object",sent.path("response_format").path("type").asText());assertFalse(sent.has("context_window"));
            assertFalse(result.toString().contains("title"));assertFalse(session.toString().contains("fixture-only-key"));
        }
    }
    @Test void cancellationCloseAndInputLimitsDoNotSendRequests(){
        var session=gateway.open(ref(),context());
        assertEquals(AiCapabilityException.Code.CANCELLED,assertThrows(AiCapabilityException.class,()->session.complete(request(),()->true)).code());
        var large=new AiCapability.Request(List.of(new AiCapability.Message(AiCapability.Role.USER,"x".repeat(9000))),128,AiCapability.Output.TEXT);
        assertEquals(AiCapabilityException.Code.INPUT_LIMIT,assertThrows(AiCapabilityException.class,()->session.complete(large,AiCapability.Cancellation.none())).code());
        session.close();assertEquals(AiCapabilityException.Code.CLOSED,assertThrows(AiCapabilityException.class,()->session.complete(request(),AiCapability.Cancellation.none())).code());assertEquals(0,calls.get());
    }
    @Test void invalidModelFailsBeforeCallingAndProviderErrorsAreSafeAndNotRetried(){
        assertEquals(AiCapabilityException.Code.CONFIGURATION,assertThrows(AiCapabilityException.class,()->gateway.open(new AiCapability.ModelRef(connection,"invented"),context())).code());
        status.set(401);response.set("fixture-private-provider-body");
        try(var session=gateway.open(ref(),context())){
            var error=assertThrows(AiCapabilityException.class,()->session.complete(request(),AiCapability.Cancellation.none()));
            assertEquals(AiCapabilityException.Code.AUTHENTICATION,error.code());assertNull(error.getCause());assertFalse(error.toString().contains("private-provider"));assertEquals(1,calls.get());
        }
    }
    @Test void structuredOutputIsValidatedAndUnknownUsageIsNotInvented(){
        try(var session=gateway.open(ref(),context())){
            response.set("{\"choices\":[{\"message\":{\"content\":\"not JSON\"}}]}");
            assertEquals(AiCapabilityException.Code.INVALID_RESPONSE,assertThrows(AiCapabilityException.class,()->session.complete(request(),AiCapability.Cancellation.none())).code());
            response.set("{\"choices\":[{\"message\":{\"content\":\"{} {}\"}}]}");
            assertEquals(AiCapabilityException.Code.INVALID_RESPONSE,assertThrows(AiCapabilityException.class,()->session.complete(request(),AiCapability.Cancellation.none())).code());
            response.set("{\"choices\":[{\"message\":{\"content\":\"{\\\"author\\\":\\\"First\\\",\\\"author\\\":\\\"Second\\\"}\"}}]}");
            assertEquals(AiCapabilityException.Code.INVALID_RESPONSE,assertThrows(AiCapabilityException.class,()->session.complete(request(),AiCapability.Cancellation.none())).code());
            response.set("{\"choices\":[{\"message\":{\"content\":\"{}\"},\"finish_reason\":\"length\"}],\"usage\":{\"prompt_tokens\":-1}}");
            var truncated=assertThrows(AiCapabilityException.class,()->session.complete(request(),AiCapability.Cancellation.none()));
            assertEquals(AiCapabilityException.Code.OUTPUT_LIMIT,truncated.code());assertNull(truncated.responseInfo().usage().inputTokens());assertNull(truncated.responseInfo().usage().totalTokens());assertEquals("length",truncated.responseInfo().finishReason());
        }
    }
    @Test void thinkingOnlyTruncationAndEmptyAnswerHaveSafeDistinctDiagnosticsAndNoRetry(){
        try(var session=gateway.open(ref(),context())){
            response.set("{\"choices\":[{\"message\":{\"content\":\"\",\"reasoning_content\":\"fixture private thinking\"},\"finish_reason\":\"length\"}],\"usage\":{\"completion_tokens\":128}}");
            var error=assertThrows(AiCapabilityException.class,()->session.complete(request(),AiCapability.Cancellation.none()));
            assertEquals(AiCapabilityException.Code.OUTPUT_LIMIT,error.code());assertEquals(128,error.responseInfo().outputBudget());assertEquals(128L,error.responseInfo().usage().outputTokens());
            assertFalse(error.toString().contains("private thinking"));assertNull(error.getCause());assertEquals(1,calls.get());
            response.set("{\"choices\":[{\"message\":{\"content\":\"\"},\"finish_reason\":\"stop\"}]}");
            var empty=assertThrows(AiCapabilityException.class,()->session.complete(request(),AiCapability.Cancellation.none()));
            assertEquals(AiCapabilityException.Code.EMPTY_RESPONSE,empty.code());assertEquals(2,calls.get());
        }
    }
}
