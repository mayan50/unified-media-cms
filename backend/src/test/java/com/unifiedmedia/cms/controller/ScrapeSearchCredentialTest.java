package com.unifiedmedia.cms.controller;

import com.unifiedmedia.cms.exception.GlobalExceptionHandler;
import com.unifiedmedia.cms.pipeline.core.ScraperSearchRequest;
import com.unifiedmedia.cms.pipeline.spi.*;
import com.unifiedmedia.cms.plugin.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.*;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import java.util.*;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@ExtendWith(MockitoExtension.class)
class ScrapeSearchCredentialTest {
    @Mock SearchProviderRegistry registry;
    @Mock SourceSearchService search;
    @InjectMocks ScrapeController controller;

    @Test void manualBookQueryUsesAutomaticNormalizationWithoutChangingAuthorOrYear() throws Exception {
        var provider=mock(ScraperSearchProvider.class);
        when(provider.getSupportedMediaTypes()).thenReturn(Set.of("Book"));
        when(registry.getProvider("jjwxc")).thenReturn(Optional.of(provider));
        when(search.search(eq(provider),any())).thenAnswer(call->{
            ScraperSearchRequest request=call.getArgument(1);
            org.junit.jupiter.api.Assertions.assertEquals(com.unifiedmedia.cms.pipeline.core.TitleMatchUtil.cleanSearchQuery("《桃李不言gl》"),request.getTitle());
            org.junit.jupiter.api.Assertions.assertEquals("一盏夜灯",request.getAuthor());
            org.junit.jupiter.api.Assertions.assertEquals(2018,request.getYear());
            return List.of();
        });
        MockMvcBuilders.standaloneSetup(controller).build().perform(post("/api/scrape/search").contentType(MediaType.APPLICATION_JSON)
            .content("{\"source\":\"jjwxc\",\"mediaType\":\"Book\",\"title\":\"《桃李不言gl》\",\"author\":\"一盏夜灯\",\"year\":2018}"))
            .andExpect(status().isOk());
    }

    @Test void nonBookQueryKeepsItsOriginalPunctuation() throws Exception {
        var provider=mock(ScraperSearchProvider.class);
        when(provider.getSupportedMediaTypes()).thenReturn(Set.of("Movie"));
        when(registry.getProvider("film")).thenReturn(Optional.of(provider));
        when(search.search(eq(provider),any())).thenAnswer(call->{
            ScraperSearchRequest request=call.getArgument(1);
            org.junit.jupiter.api.Assertions.assertEquals("Title (2020)",request.getTitle());return List.of();
        });
        MockMvcBuilders.standaloneSetup(controller).build().perform(post("/api/scrape/search").contentType(MediaType.APPLICATION_JSON)
            .content("{\"source\":\"film\",\"mediaType\":\"Movie\",\"title\":\"Title (2020)\"}"))
            .andExpect(status().isOk());
    }

    @Test void searchEndpointDelegatesToCredentialAwareService() throws Exception {
        var provider=mock(ScraperSearchProvider.class);
        when(registry.getProvider("douban")).thenReturn(Optional.of(provider));
        when(search.search(eq(provider),any())).thenAnswer(call->{
            ScraperSearchRequest request=call.getArgument(1);
            org.junit.jupiter.api.Assertions.assertEquals("测试书",request.getTitle());return List.of();
        });
        MockMvcBuilders.standaloneSetup(controller).setControllerAdvice(new GlobalExceptionHandler()).build()
                .perform(post("/api/scrape/search").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"source\":\"douban\",\"title\":\"测试书\"}"))
                .andExpect(status().isOk()).andExpect(content().json("[]"));
        verify(provider,never()).search(any());
    }

    @Test void credentialFailureIsActionableWithoutEchoingInternalDetails() throws Exception {
        var provider=mock(ScraperSearchProvider.class);
        when(registry.getProvider("douban")).thenReturn(Optional.of(provider));
        when(search.search(eq(provider),any())).thenThrow(new PipelineSecretResolutionException("fixture-private-cookie"));
        MockMvcBuilders.standaloneSetup(controller).setControllerAdvice(new GlobalExceptionHandler()).build()
                .perform(post("/api/scrape/search").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"source\":\"douban\",\"title\":\"测试书\"}"))
                .andExpect(status().isServiceUnavailable())
                .andExpect(jsonPath("$.message").value("凭据不可用，请检查主密钥及对应插件或连接的凭据配置后重试"));
    }
}
