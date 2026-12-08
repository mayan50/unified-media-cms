package com.unifiedmedia.cms.organizer.spi;

import com.unifiedmedia.cms.pipeline.core.ConfigFieldDef;
import org.pf4j.ExtensionPoint;
import java.util.List;
import java.util.Map;

/** Independent image capability; no graph, node context or port declaration. */
public interface BookImagePlugin extends BookExtension, BookImageRendering {
    @Override default String configurationEditor() { return ""; }
    /** Stable identity stored in generation recipes, not an executable class name. */
    String recipeId();
    List<ConfigFieldDef> configuration();
    default BookPluginSettings settings() {
        return new BookPluginSettings(recipeId(), new com.unifiedmedia.cms.pipeline.spi.PluginConfigurationSpec(
                configuration(), java.util.Set.of()));
    }
    void validateConfiguration(Map<String, Object> parameters);
}
