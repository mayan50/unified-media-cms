package com.unifiedmedia.cms.plugin;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class WebSearchFixedConfigurationTest {
    final InternetMetadataSettingsService settings=mock(InternetMetadataSettingsService.class);
    final WebSearchSettingsService providers=mock(WebSearchSettingsService.class);
    final InternetSearchService coordinator=mock(InternetSearchService.class);
    final WebSearchProviderRegistry registry=mock(WebSearchProviderRegistry.class);
    final JdbcTemplate jdbc=mock(JdbcTemplate.class);
    final WebSearchCapabilityService service=new WebSearchCapabilityService(jdbc,new ObjectMapper(),settings,providers,
            coordinator,registry,mock(PlatformTransactionManager.class));

    @Test void disabledSearchRemovesStaleSnapshotWithoutReadingProvidersOrSendingRequests() {
        var result=service.freezeRun(Map.of("other",1,WebSearchCapabilityService.SNAPSHOTS,List.of("stale")),List.of());
        assertEquals(Map.of("other",1),result);
        verifyNoInteractions(settings,providers,coordinator,registry,jdbc);
    }
    @Test void invalidConsumerIsRejectedBeforeConfigurationAccess() {
        assertThrows(IllegalArgumentException.class,()->service.freezeRun(Map.of(),List.of("valid","bad/consumer")));
        verifyNoInteractions(settings,providers,coordinator,registry,jdbc);
    }
    @Test void explicitConsumerFreezesOnceAndNeverExecutesSearch() {
        var choices=List.of(new InternetMetadataSettingsService.Choice("fixture",true));
        var mode=InternetMetadataSettingsService.Mode.SEQUENTIAL;
        when(settings.configuration()).thenReturn(new InternetMetadataSettingsService.Configuration(1,null,mode,choices));
        when(settings.validate(mode,choices)).thenReturn(choices);
        var reference=Map.of("$secretRef","managed:"+UUID.randomUUID());
        when(providers.freeze("fixture")).thenReturn(new WebSearchSettingsService.Frozen(null,reference,"1",Map.of("apiKey",reference)));
        var result=service.freezeRun(Map.of(),List.of("extension-owner","extension-owner"));
        assertEquals(1,((List<?>)result.get(WebSearchCapabilityService.SNAPSHOTS)).size());
        verify(providers,times(1)).freeze("fixture");
        verifyNoInteractions(coordinator,registry,jdbc);
        assertThrows(UnsupportedOperationException.class,()->result.put("modified",true));
    }
}
