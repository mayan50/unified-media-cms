package com.unifiedmedia.cms.plugin;

import com.unifiedmedia.cms.pipeline.core.PipelineNode;
import com.unifiedmedia.cms.pipeline.spi.ScraperSearchProvider;
import lombok.extern.slf4j.Slf4j;
import org.pf4j.DefaultPluginManager;
import org.pf4j.PluginWrapper;

import java.nio.file.Path;
import java.util.List;

@Slf4j
public class Pf4jPluginManager extends DefaultPluginManager {

    private final NodeRegistry nodeRegistry;
    private SearchProviderRegistry searchProviderRegistry;

    public Pf4jPluginManager(Path pluginsDir, NodeRegistry nodeRegistry) {
        super(pluginsDir);
        this.nodeRegistry = nodeRegistry;
    }

    public void setSearchProviderRegistry(SearchProviderRegistry registry) {
        this.searchProviderRegistry = registry;
    }

    public void loadAllPlugins() {
        loadPlugins();
        startPlugins();
        registerExtensions();
    }

    public int reloadAllPlugins() {
        // 先从 NodeRegistry 注销所有插件节点，防止重复注册
        for (String pluginId : getPlugins().stream().map(pw -> pw.getPluginId()).toList()) {
            nodeRegistry.unregisterPluginNodes(pluginId);
        }
        unloadPlugins();
        loadPlugins();
        startPlugins();
        registerExtensions();
        return getPlugins().size();
    }

    private void registerExtensions() {
        List<PipelineNode> nodes = getExtensions(PipelineNode.class);
        for (PipelineNode node : nodes) {
            PluginWrapper plugin = whichPlugin(node.getClass());
            String pluginId = plugin != null ? plugin.getPluginId() : "unknown";
            nodeRegistry.register(pluginId, node);
            log.info("[Pf4jPluginManager] Registered pipeline node: {} from plugin {}",
                    node.getClass().getSimpleName(), pluginId);
        }

        if (searchProviderRegistry != null) {
            List<ScraperSearchProvider> providers = getExtensions(ScraperSearchProvider.class);
            for (ScraperSearchProvider provider : providers) {
                searchProviderRegistry.register(provider);
            }
        }
    }
}
