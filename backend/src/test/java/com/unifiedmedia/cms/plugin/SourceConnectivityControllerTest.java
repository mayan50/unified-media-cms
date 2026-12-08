package com.unifiedmedia.cms.plugin;

import com.unifiedmedia.cms.pipeline.spi.MetadataSourceException;
import com.unifiedmedia.cms.pipeline.spi.ScraperSearchProvider;
import org.junit.jupiter.api.Test;
import java.util.List;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class SourceConnectivityControllerTest {
    @Test void suppliedDraftUsesDraftBoundaryInsteadOfSavedConfiguration() throws Exception {
        var provider=installed();when(sources.checkConnectivity(eq(provider),eq("douban-scraper"),any())).thenReturn(ScraperSearchProvider.CookieStatus.VALID);
        org.springframework.test.web.servlet.setup.MockMvcBuilders.standaloneSetup(controller).build().perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post("/api/plugins/douban-scraper/nodes/DoubanScraperNode/configuration/check").contentType("application/json").content("{\"values\":{},\"cookieUpdate\":{\"action\":\"REPLACE\",\"value\":\"temporary-fixture\"}}"))
          .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath("$.succeeded").value(true));
        verify(defaults,never()).effective(anyString(),anyMap());verify(sources,never()).checkConnectivity(provider);
    }
    private final NodeDefaultSettingsService defaults=mock(NodeDefaultSettingsService.class);
    private final SearchProviderRegistry registry=mock(SearchProviderRegistry.class);
    private final SourceSearchService sources=mock(SourceSearchService.class);
    private final SourceConnectivityController controller=new SourceConnectivityController(defaults,registry,sources);
    private ScraperSearchProvider installed() {
        var provider=mock(ScraperSearchProvider.class);
        when(provider.getConfigurationNodeTypeId()).thenReturn("DoubanScraperNode");
        when(registry.getAllProviders()).thenReturn(List.of(provider));
        return provider;
    }
    @Test void ownershipIsCheckedBeforeNetwork() {
        doThrow(new IllegalArgumentException("wrong owner")).when(defaults).view("wrong","DoubanScraperNode");
        assertThrows(IllegalArgumentException.class,()->controller.check("wrong","DoubanScraperNode"));
        verifyNoInteractions(registry,sources);
    }
    @Test void successfulSearchDoesNotOverrideInvalidCookie() {
        var provider=installed();
        when(sources.checkConnectivity(provider)).thenReturn(ScraperSearchProvider.CookieStatus.INVALID);
        var result=controller.check("douban-scraper","DoubanScraperNode");
        assertFalse(result.succeeded());assertEquals("COOKIE_INVALID",result.code());
        assertEquals(ScraperSearchProvider.CookieStatus.INVALID,result.cookieStatus());
    }
    @Test void validAndUnknownSessionsRemainDistinctEvenWhenSearchSucceeds() {
        var provider=installed();
        for(var status:List.of(ScraperSearchProvider.CookieStatus.VALID,ScraperSearchProvider.CookieStatus.UNKNOWN)) {
            when(sources.checkConnectivity(provider)).thenReturn(status);
            var result=controller.check("douban-scraper","DoubanScraperNode");
            assertEquals(status==ScraperSearchProvider.CookieStatus.VALID,result.succeeded());assertEquals(status,result.cookieStatus());
            if(status==ScraperSearchProvider.CookieStatus.UNKNOWN)assertEquals("COOKIE_UNVERIFIED",result.code());
        }
    }
    @Test void successHasExplicitScopeAndTimestampAndRechecksEveryTime() {
        var provider=installed();
        var result=controller.check("douban-scraper","DoubanScraperNode");
        assertTrue(result.succeeded());assertEquals("SEARCH_INTERFACE",result.checkLevel());assertNotNull(result.checkedAt());
        controller.check("douban-scraper","DoubanScraperNode");
        verify(sources,times(2)).checkConnectivity(provider);
    }
    @Test void accessFailureHasStableCodeNotAnEmptySuccess() {
        var provider=installed();
        doThrow(new MetadataSourceException(MetadataSourceException.Reason.ACCESS_DENIED)).when(sources).checkConnectivity(provider);
        var result=controller.check("douban-scraper","DoubanScraperNode");
        assertFalse(result.succeeded());assertEquals("METADATA_SOURCE_ACCESS_DENIED",result.code());
    }
    @Test void unknownFailuresNeverEchoCredentialOrUrl() {
        var provider=installed();
        doThrow(new IllegalStateException("session=fixture-private-token")).when(sources).checkConnectivity(provider);
        var result=controller.check("douban-scraper","DoubanScraperNode");
        assertFalse(result.succeeded());assertEquals("CHECK_FAILED",result.code());
        assertFalse(result.toString().contains("fixture"));
    }
    @Test void absentProviderDoesNotClaimConnectivity() {
        when(registry.getAllProviders()).thenReturn(List.of());
        assertEquals("CHECK_UNSUPPORTED",controller.check("douban-scraper","DoubanScraperNode").code());
        verifyNoInteractions(sources);
    }
    @Test void endpointIsPostAndReturnsSafeObservation() throws Exception {
        installed();
        org.springframework.test.web.servlet.setup.MockMvcBuilders.standaloneSetup(controller).build()
                .perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post(
                        "/api/plugins/douban-scraper/nodes/DoubanScraperNode/configuration/check"))
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.status().isOk())
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath("$.code").value("SEARCH_RESPONDED"))
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath("$.checkedAt").exists());
    }
}
