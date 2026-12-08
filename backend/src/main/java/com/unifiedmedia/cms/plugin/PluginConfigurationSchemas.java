package com.unifiedmedia.cms.plugin;

import com.unifiedmedia.cms.pipeline.core.ConfigFieldDef;
import org.springframework.context.annotation.Lazy;
import org.springframework.stereotype.Component;
import java.util.*;

/** Security metadata comes from direct plugin declarations, never executable node instances. */
@Component
public class PluginConfigurationSchemas {
    private final Pf4jPluginManager plugins;
    public PluginConfigurationSchemas(@Lazy Pf4jPluginManager plugins) { this.plugins = plugins; }

    public Optional<List<ConfigFieldDef>> find(String configurationId) {
        var capability = plugins.captureBookSettings().get(configurationId);
        return capability == null ? Optional.empty() : Optional.of(capability.settings().schema().fields());
    }
}
