package com.unifiedmedia.cms.product;

import com.unifiedmedia.cms.pipeline.spi.GeneratedImageRecipe;
import com.unifiedmedia.cms.plugin.NodeDefaultSettingsService;
import com.unifiedmedia.cms.plugin.Pf4jPluginManager;
import org.springframework.stereotype.Service;
import java.util.*;

/** Freeze selected image parameters without a graph instance or an executable node identifier. */
@Service
public final class BookImageConfiguration {
    private final Pf4jPluginManager plugins;
    private final NodeDefaultSettingsService settings;

    public BookImageConfiguration(Pf4jPluginManager plugins, NodeDefaultSettingsService settings) {
        this.plugins = plugins;
        this.settings = settings;
    }

    public GeneratedImageRecipe freeze(String recipeId, Map<String,Object> overrides) {
        var capability = plugins.captureBookImages().get(recipeId);
        if (capability == null) throw new IllegalArgumentException("选定的封面插件不可用");
        var frozen = settings.freezeBook(capability.plugin().settings().id(), overrides);
        if (!capability.pluginId().equals(frozen.pluginId()) || !capability.version().equals(frozen.version()))
            throw new IllegalStateException("封面插件版本在配置期间发生变化");
        if (!frozen.credentials().isEmpty()) throw new IllegalArgumentException("本地封面生成不接受凭据");
        capability.plugin().validateConfiguration(frozen.values());
        // RANDOM remains a frozen choice; actual deterministic options use the registered version's seed.
        return new GeneratedImageRecipe(capability.pluginId(), capability.version(), recipeId, frozen.values());
    }
}
