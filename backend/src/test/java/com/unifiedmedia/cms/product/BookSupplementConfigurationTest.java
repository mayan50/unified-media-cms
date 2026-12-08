package com.unifiedmedia.cms.product;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.unifiedmedia.cms.organizer.spi.*;
import com.unifiedmedia.cms.pipeline.core.ConfigFieldDef;
import com.unifiedmedia.cms.pipeline.spi.*;
import com.unifiedmedia.cms.plugin.*;
import org.junit.jupiter.api.Test;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class BookSupplementConfigurationTest {
    final Pf4jPluginManager plugins=mock(Pf4jPluginManager.class);
    final NodeDefaultSettingsService settings=mock(NodeDefaultSettingsService.class);
    final BookSupplementPlugin plugin=mock(BookSupplementPlugin.class);
    final BookSupplementConfiguration configuration=new BookSupplementConfiguration(plugins,settings);
    final String model=new AiCapability.ModelRef(UUID.randomUUID(),"fixture").configurationValue();
    void setup(String version,Map<String,Object> values) {
        when(plugin.settings()).thenReturn(new BookPluginSettings("AnalysisSettings",new PluginConfigurationSpec(
                List.of(ConfigFieldDef.aiModel("model","模型")),Set.of("model"))));
        when(plugin.declaration()).thenReturn(new BookExtension.Declaration("extension.analysis","正文分析","fixture",Set.of(BookExtension.Requirement.AI)));
        when(plugins.captureBookExtensions()).thenReturn(Map.of("extension.analysis",new Pf4jPluginManager.ExtensionCapability("analysis","1",plugin,null,null,null)));
        when(settings.freezeBook(eq("AnalysisSettings"),anyMap())).thenReturn(new NodeDefaultSettingsService.FrozenBookSettings(
                "analysis",version,"AnalysisSettings",values,Map.of()));
    }
    @Test void frozenConfigurationAndDisplayNameRoundTripAndCaptureRequiredModel() throws Exception {
        setup("1",Map.of("model",model,"requiredFields",List.of("summary")));
        var plan=configuration.freeze("extension.analysis",Map.of());
        verify(plugin).validateConfiguration(plan.settings().values());
        assertEquals("正文分析",plan.displayName());
        var use=configuration.modelUses(plan).get(0);
        assertEquals(model,use.model());assertFalse(use.optionalAssistance());
        var mapper=new ObjectMapper();
        var restored=mapper.readValue(mapper.writeValueAsBytes(plan),BookSupplementConfiguration.Plan.class);
        reset(settings,plugins);
        assertEquals(plan,restored);
        assertEquals(List.of("summary"),restored.settings().values().get("requiredFields"));
        verifyNoInteractions(settings,plugins);
    }
    @Test void driftInvalidModelAndPluginValidationAreNotIgnored() {
        setup("2",Map.of("model",model));
        assertThrows(IllegalStateException.class,()->configuration.freeze("extension.analysis",Map.of()));
        setup("1",Map.of("model","invalid"));
        assertThrows(IllegalArgumentException.class,()->configuration.freeze("extension.analysis",Map.of()));
        setup("1",Map.of("model",model,"requiredFields",List.of("unsupported")));
        doThrow(new IllegalArgumentException("unsupported field")).when(plugin).validateConfiguration(anyMap());
        assertThrows(IllegalArgumentException.class,()->configuration.freeze("extension.analysis",Map.of()));
    }
}
