package com.unifiedmedia.cms.product;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.unifiedmedia.cms.organizer.spi.BookMetadataPlugin;
import com.unifiedmedia.cms.pipeline.core.ConfigFieldDef;
import com.unifiedmedia.cms.pipeline.spi.PluginConfigurationSpec;
import com.unifiedmedia.cms.plugin.NodeDefaultSettingsService;
import com.unifiedmedia.cms.plugin.Pf4jPluginManager;
import org.junit.jupiter.api.Test;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class BookMetadataConfigurationTest {
    private final Pf4jPluginManager plugins = mock(Pf4jPluginManager.class);
    private final NodeDefaultSettingsService settings = mock(NodeDefaultSettingsService.class);
    private final BookMetadataConfiguration configuration = new BookMetadataConfiguration(plugins,settings);

    private void source(String version, Map<String,Object> values) {
        var plugin = mock(BookMetadataPlugin.class);
        when(plugin.declaration()).thenReturn(new BookMetadataPlugin.Declaration("SourceSettings","来源",true,
                new PluginConfigurationSpec(List.of(ConfigFieldDef.sourcePriority(),ConfigFieldDef.secret("cookie","Cookie")),Set.of()),Set.of()));
        when(plugins.captureBookMetadata()).thenReturn(Map.of("source",new Pf4jPluginManager.MetadataCapability("owner","1",plugin)));
        when(settings.freezeBook("SourceSettings",Map.of())).thenReturn(new NodeDefaultSettingsService.FrozenBookSettings(
                "owner",version,"SourceSettings",values,Map.of("cookie",Map.of("$secretRef","managed:"+UUID.randomUUID()))));
    }

    @Test void frozenConfigurationBindsLaterIdentityWithoutReadingLiveSettings() throws Exception {
        source("1",Map.of(ConfigFieldDef.SOURCE_PRIORITY_KEY,7));
        var original = configuration.freeze(List.of("source"),Map.of());
        var mapper = new ObjectMapper();
        var restored = mapper.readValue(mapper.writeValueAsBytes(original),BookMetadataConfiguration.Plan.class);
        reset(settings,plugins);
        var lookup = restored.lookup("书名","作者","isbn",Map.of("source","42"));
        assertEquals(7,lookup.queries().get(0).priority());
        assertEquals("来源",lookup.queries().get(0).source().displayName());
        assertEquals("42",lookup.queries().get(0).externalId());
        assertEquals(original.sources().get(0).credentials(),lookup.queries().get(0).credentials());
        verifyNoInteractions(settings,plugins);
        assertThrows(UnsupportedOperationException.class,()->restored.sources().clear());
        assertThrows(IllegalArgumentException.class,()->restored.lookup("书名",null,null,Map.of("other","42")));
    }

    @Test void pluginChangeOrUnknownConfigurationCannotBeSilentlyAdopted() {
        source("2",Map.of());
        assertThrows(IllegalStateException.class,()->configuration.freeze(List.of("source"),Map.of()));
        source("1",Map.of("unhandledOption",true));
        assertThrows(IllegalArgumentException.class,()->configuration.freeze(List.of("source"),Map.of()));
        source("1",Map.of(ConfigFieldDef.SOURCE_PRIORITY_KEY,"1.5"));
        assertThrows(IllegalArgumentException.class,()->configuration.freeze(List.of("source"),Map.of()));
    }

    @Test void emptySelectionNeverEnablesDefaultSourcesAndDuplicatesAreRejected() {
        source("1",Map.of());
        assertTrue(configuration.freeze(List.of(),Map.of()).lookup("书名",null,null,Map.of()).queries().isEmpty());
        assertThrows(IllegalArgumentException.class,()->configuration.freeze(List.of("source","source"),Map.of()));
        assertThrows(IllegalArgumentException.class,()->configuration.freeze(List.of("missing"),Map.of()));
        assertThrows(IllegalArgumentException.class,()->configuration.freeze(List.of("source"),Map.of("other",Map.of())));
        verifyNoInteractions(settings);
    }

    @Test void explicitRunOverrideUsesTheSameValidatedSettingsPath() {
        source("1",Map.of());
        var override=Map.<String,Object>of(ConfigFieldDef.SOURCE_PRIORITY_KEY,9);
        when(settings.freezeBook("SourceSettings",override)).thenReturn(new NodeDefaultSettingsService.FrozenBookSettings(
                "owner","1","SourceSettings",override,Map.of()));
        assertEquals(9,configuration.freeze(List.of("source"),Map.of("source",override)).sources().get(0).priority());
        verify(settings).freezeBook("SourceSettings",override);
    }

    @Test void failurePolicyIsFrozenAndChangesRecoveryIdentity() {
        source("1",Map.of());
        var stop = configuration.freeze(List.of("source"), Map.of(), 2, false);
        var proceed = configuration.freeze(List.of("source"), Map.of(), 2, true);
        assertEquals(3, stop.sources().get(0).plugin().maxAttempts());
        assertNotEquals(stop.lookup("书",null,null,Map.of()).fingerprint(),
                proceed.lookup("书",null,null,Map.of()).fingerprint());
        assertThrows(IllegalArgumentException.class, () -> configuration.freeze(List.of("source"),Map.of(),11,true));
    }
}
