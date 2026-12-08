package com.unifiedmedia.cms.plugin;

import com.unifiedmedia.cms.pipeline.spi.WebSearchException;
import com.unifiedmedia.cms.pipeline.spi.WebSearchProvider;
import org.junit.jupiter.api.Test;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class InternetSearchServiceTest {
    final InternetMetadataSettingsService settings=mock(InternetMetadataSettingsService.class);
    final WebSearchSettingsService search=mock(WebSearchSettingsService.class);
    final InternetSearchService service=new InternetSearchService(settings,search);
    final List<InternetMetadataSettingsService.Choice> choices=List.of(new InternetMetadataSettingsService.Choice("first",true),new InternetMetadataSettingsService.Choice("off",false),new InternetMetadataSettingsService.Choice("second",true));
    final WebSearchSettingsService.View config=new WebSearchSettingsService.View("engine",List.of("engine"),100,true,0,false);
    InternetSearchServiceTest(){
        when(settings.validate(any(),any())).thenReturn(choices);
        when(search.view(anyString())).thenReturn(config);
    }
    WebSearchProvider.Result page(String url){return new WebSearchProvider.Result("Book",url,"Author",List.of("summary"));}
    InternetSearchService.Outcome run(InternetMetadataSettingsService.Mode mode){return service.search("book",mode,choices);}
    @Test void sequentialStopsAtFirstNonemptyAndNeverUsesDisabledProvider(){
        when(search.searchConfigured("first","book",config)).thenReturn(List.of(page("https://example.org/book")));
        var result=run(InternetMetadataSettingsService.Mode.SEQUENTIAL);
        assertEquals(List.of("FOUND"),result.attempts().stream().map(InternetSearchService.Attempt::status).toList());
        verify(search,never()).searchConfigured(eq("second"),any(),any());verify(search,never()).view("off");
    }
    @Test void emptyAndQuotaAdvanceInSavedOrder(){
        when(search.searchConfigured("first","book",config)).thenReturn(List.of());
        when(search.searchConfigured("second","book",config)).thenReturn(List.of(page("https://example.org/book")));
        var result=run(InternetMetadataSettingsService.Mode.SEQUENTIAL);
        assertEquals(List.of("EMPTY","FOUND"),result.attempts().stream().map(InternetSearchService.Attempt::status).toList());
        var order=inOrder(search);order.verify(search).searchConfigured("first","book",config);order.verify(search).searchConfigured("second","book",config);
        reset(search);when(search.view(anyString())).thenReturn(config);
        when(search.searchConfigured("first","book",config)).thenThrow(new WebSearchFailure(WebSearchException.Code.QUOTA));
        when(search.searchConfigured("second","book",config)).thenReturn(List.of());
        assertEquals(List.of("QUOTA","EMPTY"),run(InternetMetadataSettingsService.Mode.SEQUENTIAL).attempts().stream().map(InternetSearchService.Attempt::status).toList());
    }
    @Test void localMonthlyLimitAdvancesButHourlyLimitDoesNot(){
        when(search.searchConfigured("first","book",config)).thenThrow(new WebSearchBudgetFailure(WebSearchBudgetFailure.Kind.MONTHLY));
        when(search.searchConfigured("second","book",config)).thenReturn(List.of());
        assertEquals("LOCAL_LIMIT",run(InternetMetadataSettingsService.Mode.SEQUENTIAL).attempts().get(0).status());
        clearInvocations(search);
        doThrow(new WebSearchBudgetFailure(WebSearchBudgetFailure.Kind.HOURLY)).when(search).searchConfigured("first","book",config);
        assertEquals("RATE_LIMIT",run(InternetMetadataSettingsService.Mode.SEQUENTIAL).attempts().get(0).status());
        verify(search,never()).searchConfigured(eq("second"),any(),any());
    }
    @Test void errorsAreNotSilentlyReclassifiedAsQuota(){
        for(var code:List.of(WebSearchException.Code.AUTH,WebSearchException.Code.NETWORK,WebSearchException.Code.TIMEOUT,WebSearchException.Code.RATE_LIMIT,WebSearchException.Code.SERVICE,WebSearchException.Code.INVALID_REQUEST,WebSearchException.Code.INVALID_RESPONSE)) {
            doThrow(new WebSearchFailure(code)).when(search).searchConfigured("first","book",config);
            assertEquals(List.of(code.name()),run(InternetMetadataSettingsService.Mode.SEQUENTIAL).attempts().stream().map(InternetSearchService.Attempt::status).toList());
        }
        verify(search,never()).searchConfigured(eq("second"),any(),any());
    }
    @Test void allModeMergesUrlsPreservingProviderEvidenceAndPartialFailures(){
        when(search.searchConfigured("first","book",config)).thenReturn(List.of(page("https://example.org/book#one")));
        when(search.searchConfigured("second","book",config)).thenReturn(List.of(page("https://example.org/book#two"),page("https://example.org/book?q=2")));
        var result=run(InternetMetadataSettingsService.Mode.ALL);
        assertEquals(2,result.results().size());assertEquals(List.of("first","second"),result.results().get(0).providerIds());assertEquals(2,result.results().get(0).snippets().size());
        when(search.searchConfigured("first","book",config)).thenThrow(new WebSearchFailure(WebSearchException.Code.AUTH));
        result=run(InternetMetadataSettingsService.Mode.ALL);
        assertEquals(List.of("AUTH","FOUND"),result.attempts().stream().map(InternetSearchService.Attempt::status).toList());assertEquals(2,result.results().size());
    }
    @Test void invalidLinksCannotAppearAsUsableResults(){
        when(search.searchConfigured("first","book",config)).thenReturn(List.of(page("javascript:alert(1)"),page("https://key@example.org/book")));
        when(search.searchConfigured("second","book",config)).thenReturn(List.of());
        assertEquals(List.of("EMPTY","EMPTY"),run(InternetMetadataSettingsService.Mode.SEQUENTIAL).attempts().stream().map(InternetSearchService.Attempt::status).toList());
    }
    @Test void allModeDoesNotSpendTheSecondProviderAfterCancellationDuringTheFirst(){
        var cancelled=new java.util.concurrent.atomic.AtomicBoolean();
        when(search.searchConfigured("first","book",config)).thenAnswer(i->{cancelled.set(true);return List.of(page("https://example.org/book"));});
        var error=assertThrows(com.unifiedmedia.cms.pipeline.spi.WebSearchCapabilityException.class,()->service.search("book",InternetMetadataSettingsService.Mode.ALL,choices,null,cancelled::get));
        assertEquals(com.unifiedmedia.cms.pipeline.spi.WebSearchCapabilityException.Code.CANCELLED,error.code());verify(search,never()).searchConfigured(eq("second"),any(),any());
    }
    @Test void preflightAndConfirmationAreBeforeEverySideEffect(){
        assertThrows(IllegalArgumentException.class,()->service.search("",InternetMetadataSettingsService.Mode.ALL,choices));
        verifyNoInteractions(search);
        var controller=new InternetMetadataController(settings,service,mock(InternetExecutionGuard.class));
        assertThrows(org.springframework.web.server.ResponseStatusException.class,()->controller.search(new InternetMetadataController.TestSearch("book",false,InternetMetadataSettingsService.Mode.ALL,choices)));
        verifyNoInteractions(search);
        when(settings.validate(any(),any())).thenThrow(new IllegalArgumentException("invalid"));
        assertThrows(IllegalArgumentException.class,()->run(InternetMetadataSettingsService.Mode.ALL));verifyNoInteractions(search);
    }
}
