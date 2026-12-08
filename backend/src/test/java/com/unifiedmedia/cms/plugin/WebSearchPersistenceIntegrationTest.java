package com.unifiedmedia.cms.plugin;

import com.unifiedmedia.cms.pipeline.spi.WebSearchProvider;
import com.unifiedmedia.cms.security.validation.CredentialPersistenceStartupValidator;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.server.ResponseStatusException;
import java.sql.*;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;
import com.unifiedmedia.cms.security.resolve.*;

/** Real PostgreSQL/crypto/transaction path; fake provider makes zero external requests. */
@SpringBootTest(webEnvironment=SpringBootTest.WebEnvironment.NONE)
@DirtiesContext(classMode=DirtiesContext.ClassMode.AFTER_CLASS)
class WebSearchPersistenceIntegrationTest {
    static final String db="web_search_it_"+UUID.randomUUID().toString().replace("-","").substring(0,10);
    static final String admin=System.getenv().getOrDefault("IT_ADMIN_URL","jdbc:postgresql://localhost:5432/postgres");
    static final String user=System.getenv().getOrDefault("IT_ADMIN_USERNAME",System.getProperty("user.name"));
    static final String password=System.getenv().getOrDefault("IT_ADMIN_PASSWORD","");
    static {
        try(var c=DriverManager.getConnection(admin,user,password);var s=c.createStatement()){s.execute("CREATE DATABASE "+db);}
        catch(Exception e){throw new IllegalStateException("Could not create isolated test database",e);}
        Runtime.getRuntime().addShutdownHook(new Thread(WebSearchPersistenceIntegrationTest::cleanup));
    }
    static void cleanup(){try(var c=DriverManager.getConnection(admin,user,password);var s=c.createStatement()){s.execute("DROP DATABASE IF EXISTS "+db+" WITH (FORCE)");}catch(Exception ignored){}}
    @AfterAll static void after(){cleanup();}
    @DynamicPropertySource static void properties(DynamicPropertyRegistry p){
        p.add("spring.datasource.url",()->admin.replaceAll("/[^/]*$","/"+db));p.add("spring.datasource.username",()->user);p.add("spring.datasource.password",()->password);
        p.add("cms.security.secrets.master-key",()->Base64.getEncoder().encodeToString(new byte[32]));
        p.add("cms.metadata-cache.redis-host",()->"");
    }
    @Autowired WebSearchSettingsService service;
    @Autowired WebSearchProviderRegistry registry;
    @Autowired JdbcTemplate jdbc;
    @Autowired CredentialPersistenceStartupValidator audit;
    @Test void encryptedPersistenceExplicitConsentQuotaAndRestartCounter() {
        registry.replaceAll(List.of(new WebSearchProvider(){
            public String id(){return "brave-search";}
            public List<String> engines(){return List.of("brave");}
            public boolean supportsConnectionCheck(){return true;}
            public AccountInfo checkConnection(byte[] key){return null;}
            public List<Result> search(Query q,byte[] key){assertEquals("fixture-only-api-key",new String(key,java.nio.charset.StandardCharsets.UTF_8));return List.of(new Result("Book","https://example.org","Author",List.of()));}
        }));
        var draft=new SecretFieldUpdate(SecretUpdateAction.REPLACE,"fixture-only-api-key");
        assertThrows(ResponseStatusException.class,()->service.save("brave-search",new WebSearchSettingsService.Update("brave",1,draft)));
        var verified=service.check("brave-search",new WebSearchSettingsService.CheckRequest(draft));
        var saved=service.save("brave-search",new WebSearchSettingsService.Update("brave",1,draft,verified.verificationToken()));
        assertTrue(saved.keyConfigured());assertTrue(saved.connectionCheckSupported());
        String stored=jdbc.queryForObject("select setting_value from app_settings where setting_key='plugin.web-search.brave-search.secrets'",String.class);
        assertFalse(stored.contains("fixture-only-api-key"));assertTrue(stored.contains("$secretRef"));
        assertFalse(new com.fasterxml.jackson.databind.ObjectMapper().valueToTree(saved).toString().contains("$secretRef"));
        assertEquals(0,audit.auditAll().plaintext());
        assertThrows(ResponseStatusException.class,()->service.search("brave-search",new WebSearchSettingsService.Request("book",false)));
        assertEquals(0,service.view("brave-search").used());
        assertEquals(1,service.search("brave-search",new WebSearchSettingsService.Request("book",true)).size());
        assertEquals(1,new WebSearchBudget(jdbc).used("brave-search"));
        var error=assertThrows(ResponseStatusException.class,()->service.search("brave-search",new WebSearchSettingsService.Request("book",true)));
        assertEquals(429,error.getStatusCode().value());assertEquals(1,service.view("brave-search").used());
        service.save("brave-search",new WebSearchSettingsService.Update("brave",2,SecretFieldUpdate.keep()));
        assertEquals(1,service.search("brave-search",new WebSearchSettingsService.Request("book",true)).size());assertEquals(2,new WebSearchBudget(jdbc).used("brave-search"));
        service.save("brave-search",new WebSearchSettingsService.Update("brave",1,new SecretFieldUpdate(SecretUpdateAction.CLEAR,null)));
        assertFalse(service.view("brave-search").keyConfigured());assertEquals(2,service.view("brave-search").used());
    }
    @Autowired WebSearchBudget budget;
    @Test void draftChecksAndSearchDoNotCreateSettingsOrManagedSecrets(){
        registry.replaceAll(List.of(new WebSearchProvider(){
            public String id(){return "serpapi-search";}
            public List<String> engines(){return List.of("google","baidu");}
            public boolean supportsConnectionCheck(){return true;}
            public AccountInfo checkConnection(byte[] key){assertEquals("draft-only-key",new String(key,java.nio.charset.StandardCharsets.UTF_8));return new AccountInfo(250,240,10,50,0,null);}
            public List<Result> search(Query query,byte[] key){assertEquals("baidu",query.engine());return List.of();}
        }));
        int beforeSettings=jdbc.queryForObject("select count(*) from app_settings",Integer.class);
        int beforeSecrets=jdbc.queryForObject("select count(*) from managed_secrets",Integer.class);
        var draft=new SecretFieldUpdate(SecretUpdateAction.REPLACE,"draft-only-key");
        assertFalse(service.view("serpapi-search").keyConfigured());
        service.check("serpapi-search",new WebSearchSettingsService.CheckRequest(draft));
        assertEquals(0,service.view("serpapi-search").used());
        service.search("serpapi-search",new WebSearchSettingsService.Request("book",true,"baidu",draft));
        assertEquals(beforeSettings,jdbc.queryForObject("select count(*) from app_settings",Integer.class));
        assertEquals(beforeSecrets,jdbc.queryForObject("select count(*) from managed_secrets",Integer.class));
        assertEquals("google",service.view("serpapi-search").engine());
        assertFalse(service.view("serpapi-search").keyConfigured());
        assertEquals(1,service.view("serpapi-search").used());
    }
    @Test void hourlyBudgetHasNoArbitrarySeventyTwoSecondWait(){
        budget.reserve("serp-hour-fixture",null,2);
        budget.reserve("serp-hour-fixture",null,2);
        assertEquals(2,new WebSearchBudget(jdbc).used("serp-hour-fixture"));
        assertThrows(ResponseStatusException.class,()->budget.reserve("serp-hour-fixture",null,2));
        assertEquals(2,budget.used("serp-hour-fixture"));
    }
}
