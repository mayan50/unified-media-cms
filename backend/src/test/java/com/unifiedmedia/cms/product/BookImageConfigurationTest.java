package com.unifiedmedia.cms.product;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.unifiedmedia.cms.organizer.spi.*;
import com.unifiedmedia.cms.pipeline.spi.*;
import com.unifiedmedia.cms.plugin.*;
import org.junit.jupiter.api.Test;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class BookImageConfigurationTest {
    final Pf4jPluginManager plugins = mock(Pf4jPluginManager.class);
    final NodeDefaultSettingsService settings = mock(NodeDefaultSettingsService.class);
    final BookImagePlugin image = mock(BookImagePlugin.class);
    final BookImageConfiguration configuration = new BookImageConfiguration(plugins, settings);

    void setup(String version, Map<String,Map<String,Object>> credentials) {
        when(image.settings()).thenReturn(new BookPluginSettings("ImageSettings",new PluginConfigurationSpec(List.of(),Set.of())));
        when(plugins.captureBookImages()).thenReturn(Map.of("recipe",new Pf4jPluginManager.ImageCapability("image","1",image)));
        when(settings.freezeBook(eq("ImageSettings"),anyMap())).thenReturn(new NodeDefaultSettingsService.FrozenBookSettings(
                "image",version,"ImageSettings",Map.of("layout","RANDOM"),credentials));
    }
    @Test void recipeRetainsFrozenParametersAndOwnerWithoutChoosingRandomStyleEarly() throws Exception {
        setup("1",Map.of());
        var overrides=Map.<String,Object>of("layout","RANDOM");
        var recipe=configuration.freeze("recipe",overrides);
        verify(settings).freezeBook("ImageSettings",overrides);
        verify(image).validateConfiguration(overrides);
        verify(image,never()).effectiveParameters(any(),anyMap());
        var mapper=new ObjectMapper();
        assertEquals(recipe,mapper.readValue(mapper.writeValueAsBytes(recipe),GeneratedImageRecipe.class));
        assertEquals("RANDOM",recipe.parameters().get("layout"));
    }
    @Test void missingPluginVersionChangeAndCredentialsAreRejected() {
        assertThrows(IllegalArgumentException.class,()->configuration.freeze("missing",Map.of()));
        setup("2",Map.of());
        assertThrows(IllegalStateException.class,()->configuration.freeze("recipe",Map.of()));
        setup("1",Map.of("token",Map.of("$secretRef","managed:"+UUID.randomUUID())));
        assertThrows(IllegalArgumentException.class,()->configuration.freeze("recipe",Map.of()));
    }
}
