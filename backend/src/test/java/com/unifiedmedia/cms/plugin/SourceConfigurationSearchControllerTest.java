package com.unifiedmedia.cms.plugin;

import com.unifiedmedia.cms.pipeline.core.*;
import com.unifiedmedia.cms.pipeline.spi.ScraperSearchProvider;
import com.unifiedmedia.cms.exception.GlobalExceptionHandler;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import java.util.*;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;
import static org.junit.jupiter.api.Assertions.*;

class SourceConfigurationSearchControllerTest {
    private final SearchProviderRegistry registry=new SearchProviderRegistry();
    private final SourceSearchService sources=mock(SourceSearchService.class);
    private final ScraperSearchProvider provider=mock(ScraperSearchProvider.class);
    private final SourceConfigurationSearchController controller=new SourceConfigurationSearchController(registry,sources);
    SourceConfigurationSearchControllerTest(){
        when(provider.getSource()).thenReturn("fixture");when(provider.getConfigurationNodeTypeId()).thenReturn("FixtureSource");
        when(provider.getSupportedMediaTypes()).thenReturn(Set.of("Book"));when(provider.getSearchFields()).thenReturn(List.of(
                new SearchFieldDef("title","书名",SearchFieldDef.FieldType.TEXT,true),new SearchFieldDef("author","作者",SearchFieldDef.FieldType.TEXT,false)));
        registry.register(provider);
    }
    @Test void usesTypedQueriesAndCurrentDraftWithoutReflectingSecrets()throws Exception{
        when(sources.search(eq(provider),any(),eq("fixture-plugin"),any())).thenAnswer(call->{
            ScraperSearchRequest request=call.getArgument(1);assertEquals("刘慈欣",request.getAuthor());assertEquals(TitleMatchUtil.cleanSearchQuery("《三体》"),request.getTitle());
            NodeDefaultSettingsController.ConfigurationUpdate draft=call.getArgument(3);assertEquals("REPLACE",draft.cookieUpdate().action().name());assertFalse(draft.toString().contains("fixture-private"));return List.of();
        });
        MockMvcBuilders.standaloneSetup(controller).setControllerAdvice(new GlobalExceptionHandler()).build()
            .perform(post("/api/plugins/fixture-plugin/nodes/FixtureSource/configuration/search").contentType(MediaType.APPLICATION_JSON)
                .content("{\"query\":{\"title\":\"《三体》\",\"author\":\"刘慈欣\"},\"configuration\":{\"values\":{},\"cookieUpdate\":{\"action\":\"REPLACE\",\"value\":\"fixture-private\"}}}"))
            .andExpect(status().isOk()).andExpect(content().json("[]"));
    }
    @Test void invalidOrUnknownQueryFieldsNeverCallTheSource()throws Exception{
        var mvc=MockMvcBuilders.standaloneSetup(controller).setControllerAdvice(new GlobalExceptionHandler()).build();
        for(String query:List.of("{}","{\"author\":\"刘慈欣\"}","{\"title\":\"三体\",\"endpoint\":\"https://example.org\"}","{\"title\":\"bad\\nquery\"}"))
            mvc.perform(post("/api/plugins/fixture-plugin/nodes/FixtureSource/configuration/search").contentType(MediaType.APPLICATION_JSON).content("{\"query\":"+query+"}"))
                    .andExpect(status().isBadRequest());
        verifyNoInteractions(sources);
    }
    @Test void identifierTakesPrecedenceAndWaivesRequiredTitle()throws Exception{
        when(sources.search(eq(provider),any(),eq("fixture-plugin"),any())).thenAnswer(call->{
            ScraperSearchRequest request=call.getArgument(1);
            assertEquals("2735704",request.getExternalId());
            assertEquals("2735704",request.getQuery());
            assertNull(request.getTitle());
            return List.of();
        });
        var mvc=MockMvcBuilders.standaloneSetup(controller).setControllerAdvice(new GlobalExceptionHandler()).build();
        // 只填编号：声明的必填书名可空，编号即查询词，不做标题归一化。
        mvc.perform(post("/api/plugins/fixture-plugin/nodes/FixtureSource/configuration/search").contentType(MediaType.APPLICATION_JSON)
                .content("{\"query\":{\"externalId\":\"2735704\"}}"))
            .andExpect(status().isOk()).andExpect(content().json("[]"));
        // 编号优先于书名：书名被忽略，仍按编号直达。
        mvc.perform(post("/api/plugins/fixture-plugin/nodes/FixtureSource/configuration/search").contentType(MediaType.APPLICATION_JSON)
                .content("{\"query\":{\"externalId\":\"2735704\",\"title\":\"《三体》\"}}"))
            .andExpect(status().isOk()).andExpect(content().json("[]"));
        verify(sources,times(2)).search(eq(provider),any(),eq("fixture-plugin"),any());
    }
    @Test void invalidIdentifierNeverCallsTheSource()throws Exception{
        var mvc=MockMvcBuilders.standaloneSetup(controller).setControllerAdvice(new GlobalExceptionHandler()).build();
        for(String identifier:List.of("bad\\nquery","x".repeat(501)))
            mvc.perform(post("/api/plugins/fixture-plugin/nodes/FixtureSource/configuration/search").contentType(MediaType.APPLICATION_JSON)
                    .content("{\"query\":{\"externalId\":\""+identifier+"\"}}"))
                    .andExpect(status().isBadRequest());
        verifyNoInteractions(sources);
    }
}
