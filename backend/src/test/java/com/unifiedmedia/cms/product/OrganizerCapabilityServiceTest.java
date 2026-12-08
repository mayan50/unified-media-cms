package com.unifiedmedia.cms.product;

import com.unifiedmedia.cms.plugin.*;
import com.unifiedmedia.cms.service.SettingsService;
import org.junit.jupiter.api.Test;
import java.util.Map;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class OrganizerCapabilityServiceTest {
    private final SettingsService settings=mock(SettingsService.class);
    private final SourceSearchService sources=mock(SourceSearchService.class);
    private final NodeDefaultSettingsService defaults=mock(NodeDefaultSettingsService.class);
    private final OrganizerSourceRegistry sourceRegistry=OrganizerTestSources.registry();
    private final OrganizerCapabilityService service=new OrganizerCapabilityService(settings,sources,defaults,sourceRegistry);

    @Test void extractionRemainsReadyWithoutAiCapability(){
        var schema=new com.unifiedmedia.cms.organizer.spi.BookPluginSettings("OptionalExtraction",
                new com.unifiedmedia.cms.pipeline.spi.PluginConfigurationSpec(java.util.List.of(
                        com.unifiedmedia.cms.pipeline.core.ConfigFieldDef.aiModel("model","模型")),java.util.Set.of()));
        when(sourceRegistry.identities()).thenReturn(java.util.List.of(new OrganizerSourceRegistry.Identity("fixture","1",schema)));
        when(defaults.freezeBook("OptionalExtraction",Map.of())).thenReturn(new NodeDefaultSettingsService.FrozenBookSettings(
                "fixture","1","OptionalExtraction",Map.of("model","unavailable"),Map.of()));
        var extraction=service.current().stream().filter(item->item.group().equals("extraction")).findFirst().orElseThrow();
        assertTrue(extraction.configured());assertEquals(OrganizerCapabilityService.State.READY_UNCHECKED,extraction.state());
        assertTrue(extraction.reason().contains("仍使用原有方式"));
    }

    @Test void missingPluginDoesNotResolveSecretsOrProbeNetwork() {
        var source=sourceRegistry.current().stream().filter(item->item.id().equals("jjwxc")).findFirst().orElseThrow();
        when(sourceRegistry.current()).thenReturn(java.util.List.of());
        var result=service.check("metadata.jjwxc",source);
        assertFalse(result.installed());assertFalse(result.configured());
        assertEquals(OrganizerCapabilityService.State.NOT_INSTALLED,result.state());
        verifyNoInteractions(settings,sources,defaults);
    }
    @Test void anonymousSourceIsReadyButNotClaimedConnected() {
        var result=service.check("metadata.jjwxc");
        assertTrue(result.configured());assertEquals(OrganizerCapabilityService.State.READY_UNCHECKED,result.state());
        verify(sources).checkConfiguration("JjwxcScraperNode");
    }
    @Test void unreadableCredentialFailsOnlyItsCapabilityWithoutLeaking() {
        doThrow(new IllegalStateException("session=fixture-private")).when(sources).checkConfiguration("DoubanScraperNode");
        var result=service.check("metadata.douban");
        assertFalse(result.configured());assertEquals(OrganizerCapabilityService.State.CONFIGURATION_ERROR,result.state());
        assertFalse(result.toString().contains("fixture-private"));
    }
    @Test void malformedOrdinaryDefaultFailsClosedBeforeSourceRequest() {
        when(defaults.effective("DoubanScraperNode",Map.of())).thenThrow(new IllegalStateException("private"));
        assertFalse(service.check("metadata.douban").configured());verifyNoInteractions(sources);
    }
    @Test void retiredAiCapabilityIsNotExposed() {
        when(sourceRegistry.current()).thenReturn(java.util.List.of());
        assertThrows(IllegalArgumentException.class,()->service.check("analysis.ai"));
        assertTrue(service.current().stream().noneMatch(item->item.id().equals("analysis.ai")));
        verifyNoInteractions(sources,settings);
    }
    @Test void everyReadRechecksCurrentConfigurationInsteadOfReusingOldVerdict() {
        doNothing().doThrow(new IllegalStateException("private")).when(sources).checkConfiguration("DoubanScraperNode");
        assertTrue(service.check("metadata.douban").configured());
        assertFalse(service.check("metadata.douban").configured());
        verify(sources,times(2)).checkConfiguration("DoubanScraperNode");
    }
}
