package com.unifiedmedia.cms.plugin;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.unifiedmedia.cms.entity.AppSetting;
import com.unifiedmedia.cms.repository.AppSettingRepository;
import com.unifiedmedia.cms.service.SettingsService;
import com.unifiedmedia.cms.security.resolve.*;
import com.unifiedmedia.cms.pipeline.spi.*;
import org.junit.jupiter.api.Test;
import org.springframework.web.server.ResponseStatusException;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class WebSearchSettingsServiceTest {
    final WebSearchProviderRegistry registry=new WebSearchProviderRegistry();
    final WebSearchProvider provider=mock(WebSearchProvider.class);
    final SettingsService settings=mock(SettingsService.class);
    final SecretConfigWriteService secrets=mock(SecretConfigWriteService.class);
    final SecretConfigValueResolver resolver=mock(SecretConfigValueResolver.class);
    final WebSearchBudget budget=mock(WebSearchBudget.class);
    final AppSettingRepository repository=mock(AppSettingRepository.class);
    final WebSearchSettingsService service=new WebSearchSettingsService(registry,settings,new ObjectMapper(),secrets,resolver,budget,repository);
    WebSearchSettingsServiceTest(){
        when(provider.configuration()).thenCallRealMethod();when(provider.searchConfigured(any(),any())).thenCallRealMethod();when(provider.checkConfiguredConnection(any())).thenCallRealMethod();
        when(provider.id()).thenReturn("brave-search");when(provider.engines()).thenReturn(List.of("brave"));when(provider.defaultMonthlyRequestLimit()).thenReturn(1000);registry.replaceAll(List.of(provider));
        when(settings.getSetting(anyString())).thenReturn(Optional.empty());
    }
    void configured(){
        when(settings.getSetting("plugin.web-search.brave-search")).thenReturn(Optional.of(AppSetting.builder().settingValue("{\"enabled\":false,\"engine\":\"brave\",\"monthlyRequestLimit\":20,\"freeQuotaConfirmed\":false}").build()));
        when(settings.getSetting("plugin.web-search.brave-search.secrets")).thenReturn(Optional.of(AppSetting.builder().settingValue("{\"apiKey\":{\"$secretRef\":\"env:TEST_KEY\"}}").build()));
    }
    @Test void defaultsAndMissingConfirmationNeverSearch(){
        assertEquals(1000,service.view("brave-search").monthlyRequestLimit());assertFalse(service.view("brave-search").keyConfigured());
        when(resolver.resolveSensitiveValue(any())).thenReturn(Optional.empty());
        assertThrows(ResponseStatusException.class,()->service.search("brave-search",new WebSearchSettingsService.Request("book",true)));
        configured();assertThrows(ResponseStatusException.class,()->service.search("brave-search",new WebSearchSettingsService.Request("book",false)));
        verify(provider,never()).search(any(),any());verify(budget,never()).reserve(any(),any(),any());
    }
    @Test void searchReservesBeforeCallAndWipesBorrowedBytes(){
        configured();var secret=ResolvedSecret.of(new byte[]{42,43},ResolvedSecret.Source.MANAGED);
        when(resolver.resolveSensitiveValue(any())).thenReturn(Optional.of(secret));
        final byte[][] captured={null};
        when(provider.search(any(),any())).thenAnswer(invocation->{captured[0]=invocation.getArgument(1);return List.of(new WebSearchProvider.Result("Book","https://example.org","Author",List.of()));});
        assertEquals(1,service.search("brave-search",new WebSearchSettingsService.Request("book",true)).size());
        var ordered=inOrder(budget,provider);ordered.verify(budget).reserve("brave-search",20,null);ordered.verify(provider).search(any(),any());
        assertArrayEquals(new byte[]{0,0},captured[0]);assertTrue(secret.isClosed());
    }
    @Test void quotaRejectAndProviderFailureDoNotRetry(){
        configured();when(resolver.resolveSensitiveValue(any())).thenAnswer(i->Optional.of(ResolvedSecret.of(new byte[]{42},ResolvedSecret.Source.MANAGED)));
        doThrow(new ResponseStatusException(org.springframework.http.HttpStatus.TOO_MANY_REQUESTS)).when(budget).reserve(any(),any(),any());
        assertThrows(ResponseStatusException.class,()->service.search("brave-search",new WebSearchSettingsService.Request("book",true)));
        verify(provider,never()).search(any(),any());
        reset(budget);when(provider.search(any(),any())).thenThrow(new WebSearchException(WebSearchException.Code.AUTH));
        var error=assertThrows(ResponseStatusException.class,()->service.search("brave-search",new WebSearchSettingsService.Request("book",true)));
        assertEquals(502,error.getStatusCode().value());verify(provider,times(1)).search(any(),any());
    }
    @Test void everyProviderSearchUsesTheHostResultBoundaryAndWipesKeysOnInvalidOutput(){
        configured();when(resolver.resolveSensitiveValue(any())).thenAnswer(i->Optional.of(ResolvedSecret.of(new byte[]{42},ResolvedSecret.Source.MANAGED)));
        final byte[][] captured={null};
        when(provider.search(any(),any())).thenAnswer(i->{captured[0]=i.getArgument(1);return List.of(new WebSearchProvider.Result("<b>Book</b>","https://example.org/book#x","Author &amp; Title",null));});
        var result=service.search("brave-search",new WebSearchSettingsService.Request("book",true));
        assertEquals("Book",result.get(0).title());assertEquals("Author & Title",result.get(0).description());
        assertArrayEquals(new byte[]{0},captured[0]);
        when(provider.search(any(),any())).thenReturn(null);
        assertEquals("WEB_SEARCH_INVALID_RESPONSE",assertThrows(WebSearchFailure.class,()->service.searchConfigured("brave-search","book",service.view("brave-search"))).code());
        verify(provider,times(2)).search(any(),any());
    }
    @Test void frozenProviderVersionSurvivesSerializationAndDriftFailsBeforeBorrowingKeysOrSpending()throws Exception{
        configured();registry.replaceAll(List.of(provider),Map.of(provider.id(),"1.0.0"));
        when(resolver.resolveSensitiveValue(any())).thenAnswer(i->Optional.of(ResolvedSecret.of(new byte[]{42},ResolvedSecret.Source.MANAGED)));
        var mapper=new ObjectMapper();var frozen=mapper.readValue(mapper.writeValueAsBytes(service.freeze(provider.id())),WebSearchSettingsService.Frozen.class);
        assertEquals("1.0.0",frozen.providerVersion());
        service.searchFrozen(provider.id(),"book",frozen);verify(provider).search(any(),any());
        registry.replaceAll(List.of(provider),Map.of(provider.id(),"2.0.0"));
        clearInvocations(provider,resolver,budget);
        var failure=assertThrows(ResponseStatusException.class,()->service.searchFrozen(provider.id(),"book",frozen));
        assertEquals(409,failure.getStatusCode().value());verifyNoInteractions(resolver,budget);verify(provider,never()).search(any(),any());
        var old=new WebSearchSettingsService.Frozen(frozen.config(),frozen.apiKey());
        assertThrows(ResponseStatusException.class,()->service.searchFrozen(provider.id(),"book",old));
        verifyNoInteractions(resolver,budget);
    }
    @Test void invalidSettingsDoNotPersist(){
        assertThrows(ResponseStatusException.class,()->service.save("brave-search",new WebSearchSettingsService.Update("bing",20,null)));
        assertThrows(ResponseStatusException.class,()->service.save("brave-search",new WebSearchSettingsService.Update("brave",0,null)));
        verify(settings,never()).saveSetting(anyString(),any());
    }
    @Test void positiveCapsAreNotRestrictedByAnArbitraryTenThousandMaximum(){
        assertDoesNotThrow(()->service.save("brave-search",new WebSearchSettingsService.Update("brave",16000,null)));
        verify(settings).saveSetting(eq("plugin.web-search.brave-search"),argThat(value->value instanceof Map<?,?> map&&Integer.valueOf(16000).equals(map.get("monthlyRequestLimit"))));
    }
    @Test void unsupportedCheckNeverRunsSearchOrBorrowsKey(){
        assertEquals("UNSUPPORTED",service.check("brave-search").status());
        verifyNoInteractions(resolver,budget);verify(provider,never()).search(any(),any());
    }
    void serp(){
        when(provider.id()).thenReturn("serpapi-search");when(provider.engines()).thenReturn(List.of("google","baidu","bing"));
        when(provider.defaultMonthlyRequestLimit()).thenReturn(250);
        when(provider.supportsConnectionCheck()).thenReturn(true);registry.replaceAll(List.of(provider));
        when(settings.getSetting("plugin.web-search.serpapi-search.secrets")).thenReturn(Optional.of(AppSetting.builder().settingValue("{\"apiKey\":{\"$secretRef\":\"env:TEST_KEY\"}}").build()));
        when(resolver.resolveSensitiveValue(any())).thenAnswer(i->Optional.of(ResolvedSecret.of(new byte[]{42},ResolvedSecret.Source.MANAGED)));
    }
    @Test void freeConnectionCheckReadsAccountOnlyWithoutBudgetOrSearch(){
        serp();assertEquals(250,service.view("serpapi-search").monthlyRequestLimit());
        when(provider.checkConnection(any())).thenReturn(new WebSearchProvider.AccountInfo(250,240,10,50,2,"2026-11-15"));
        assertEquals(240,service.check("serpapi-search").account().remaining());
        verify(provider,times(1)).checkConnection(any());verify(provider,never()).search(any(),any());verify(budget,never()).reserve(any(),any(),any());
    }
    @Test void emptyAccountQuotaAndFailedCheckNeverSendSearch(){
        serp();when(provider.checkConnection(any())).thenReturn(new WebSearchProvider.AccountInfo(250,0,250,50,1,null));
        var quota=assertThrows(WebSearchFailure.class,()->service.search("serpapi-search",new WebSearchSettingsService.Request("book",true)));
        assertEquals("WEB_SEARCH_QUOTA",quota.code());
        when(provider.checkConnection(any())).thenThrow(new WebSearchException(WebSearchException.Code.AUTH));
        assertThrows(WebSearchFailure.class,()->service.search("serpapi-search",new WebSearchSettingsService.Request("book",true)));
        verify(provider,never()).search(any(),any());verify(budget,never()).reserve(any(),any(),any());
    }
    @Test void draftKeyCheckNeverPersistsOrResolvesSavedCredentialsAndWipesItsCopy(){
        serp();final byte[][] captured={null};
        when(provider.checkConnection(any())).thenAnswer(i->{captured[0]=i.getArgument(0);assertEquals("draft-key",new String(captured[0],java.nio.charset.StandardCharsets.UTF_8));return new WebSearchProvider.AccountInfo(250,240,10,50,1,null);});
        assertEquals("CONNECTED",service.check("serpapi-search",new WebSearchSettingsService.CheckRequest(new SecretFieldUpdate(SecretUpdateAction.REPLACE,"draft-key"))).status());
        assertArrayEquals(new byte[9],captured[0]);verifyNoInteractions(resolver,secrets,repository);
        verify(settings,never()).saveSetting(anyString(),any());verify(provider,never()).search(any(),any());
    }
    @Test void draftSearchUsesChosenEngineWithoutChangingSavedDefaults(){
        serp();when(provider.checkConnection(any())).thenReturn(new WebSearchProvider.AccountInfo(250,240,10,50,1,null));
        when(provider.search(any(),any())).thenAnswer(i->{WebSearchProvider.Query q=i.getArgument(0);assertEquals("baidu",q.engine());assertEquals("draft-key",new String((byte[])i.getArgument(1),java.nio.charset.StandardCharsets.UTF_8));return List.of();});
        service.search("serpapi-search",new WebSearchSettingsService.Request("book",true,"baidu",new SecretFieldUpdate(SecretUpdateAction.REPLACE,"draft-key")));
        verify(settings,never()).saveSetting(anyString(),any());verifyNoInteractions(resolver,secrets,repository);
        assertEquals("google",service.view("serpapi-search").engine());
    }
    @Test void invalidOrClearedDraftNeverFallsBackToSavedKey(){
        serp();
        for(var change:List.of(new SecretFieldUpdate(SecretUpdateAction.CLEAR,null),new SecretFieldUpdate(SecretUpdateAction.REPLACE," "),new SecretFieldUpdate(SecretUpdateAction.KEEP,"unexpected")))
            assertThrows(ResponseStatusException.class,()->service.check("serpapi-search",new WebSearchSettingsService.CheckRequest(change)));
        verify(provider,never()).checkConnection(any());verifyNoInteractions(resolver,secrets,repository);
    }
    @Test void replacementRequiresVerificationForExactProviderAndKey(){
        serp();var draft=new SecretFieldUpdate(SecretUpdateAction.REPLACE,"draft-key");
        assertThrows(ResponseStatusException.class,()->service.save("serpapi-search",new WebSearchSettingsService.Update("google",250,draft)));
        var check=service.check("serpapi-search",new WebSearchSettingsService.CheckRequest(draft));
        assertNotNull(check.verificationToken()); // Account information is optional.
        assertThrows(ResponseStatusException.class,()->service.save("serpapi-search",new WebSearchSettingsService.Update("google",250,new SecretFieldUpdate(SecretUpdateAction.REPLACE,"other-key"),check.verificationToken())));
        assertDoesNotThrow(()->service.save("serpapi-search",new WebSearchSettingsService.Update("google",250,draft,check.verificationToken())));
        verify(secrets,times(1)).protectForUpdate(any(),eq(draft));
        when(provider.checkConnection(any())).thenThrow(new WebSearchException(WebSearchException.Code.AUTH));
        assertThrows(WebSearchFailure.class,()->service.check("serpapi-search",new WebSearchSettingsService.CheckRequest(draft)));
        assertThrows(ResponseStatusException.class,()->service.save("serpapi-search",new WebSearchSettingsService.Update("google",250,draft,check.verificationToken())));
    }
    @Test void paidCheckRequiresConfirmationReservesOnceAndDoesNotDoubleSearch(){
        when(provider.supportsConnectionCheck()).thenReturn(true);
        when(provider.connectionCheckConsumesSearch()).thenReturn(true);
        var draft=new SecretFieldUpdate(SecretUpdateAction.REPLACE,"draft-key");
        assertThrows(ResponseStatusException.class,()->service.check("brave-search",new WebSearchSettingsService.CheckRequest(draft)));
        verifyNoInteractions(resolver,budget);
        assertEquals("CONNECTED",service.check("brave-search",new WebSearchSettingsService.CheckRequest(draft,true)).status());
        verify(budget).reserve("brave-search",1000,null);verify(provider).checkConnection(any());
        service.search("brave-search",new WebSearchSettingsService.Request("book",true,"brave",draft));
        verify(provider,times(1)).checkConnection(any());verify(provider,times(1)).search(any(),any());
    }
    @Test void optionalAccountFailureDoesNotBlockActualSearch(){
        serp();when(provider.checkConnection(any())).thenThrow(new WebSearchException(WebSearchException.Code.NETWORK));
        assertDoesNotThrow(()->service.search("serpapi-search",new WebSearchSettingsService.Request("book",true,"google",new SecretFieldUpdate(SecretUpdateAction.REPLACE,"draft-key"))));
        verify(provider).search(any(),any());
    }
}
