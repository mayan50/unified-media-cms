package com.unifiedmedia.cms.config;

import com.unifiedmedia.cms.plugin.Pf4jPluginManager;
import com.unifiedmedia.cms.plugin.PluginWatcherService;
import com.unifiedmedia.cms.plugin.PluginReloadCoordinator;
import com.unifiedmedia.cms.plugin.SearchProviderRegistry;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.nio.file.Path;

@Configuration
public class PipelineAutoConfiguration {

    @Value("${cms.plugin.dir:${cms.project-root}/plugins}")
    private String pluginDirPath;

    private boolean isDevMode() {
        return "development".equalsIgnoreCase(System.getProperty("pf4j.mode", "deployment"));
    }

    private Path resolvePluginDir() {
        Path dir;
        if (isDevMode()) {
            dir = ProjectDataRoot.resolveProjectRoot().resolve("plugins").toAbsolutePath().normalize();
        } else {
            dir = Path.of(pluginDirPath).toAbsolutePath().normalize();
        }
        try {
            if (!java.nio.file.Files.exists(dir)) java.nio.file.Files.createDirectories(dir);
        } catch (java.io.IOException e) { throw new RuntimeException("Cannot create plugin dir: " + dir, e); }
        return dir;
    }

    @Bean
    public SearchProviderRegistry searchProviderRegistry() { return new SearchProviderRegistry(); }


    // ── PF4J Plugin Manager ──
    @Bean
    public Pf4jPluginManager pf4jPluginManager(SearchProviderRegistry searchProviderRegistry,
            com.unifiedmedia.cms.pipeline.spi.MetadataLookupCache metadataCache,
            com.unifiedmedia.cms.plugin.WebSearchProviderRegistry webSearchProviders,
            com.unifiedmedia.cms.ai.AiCapabilityService aiCapabilities,com.unifiedmedia.cms.ai.AiMetadataMemoService aiMemos,
            com.unifiedmedia.cms.plugin.WebSearchCapabilityService searchCapabilities,
            com.unifiedmedia.cms.pipeline.storage.StorageProviderRegistry storageProviders) {
        Pf4jPluginManager pm = new Pf4jPluginManager(resolvePluginDir());
        pm.setSearchProviderRegistry(searchProviderRegistry);
        pm.setStorageProviders(storageProviders);
        pm.setWebSearchProviderRegistry(webSearchProviders);
        pm.setMetadataLookupCache(metadataCache);
        pm.setAiCapabilities(aiCapabilities::forConsumer);
        pm.setAiMetadataMemos(aiMemos::forConsumer);
        pm.setSearchCapabilities(searchCapabilities::forConsumer);
        pm.loadAllPlugins();
        return pm;
    }

    @Bean
    public PluginWatcherService pluginWatcherService(PluginReloadCoordinator reloadCoordinator) throws Exception {
        return new PluginWatcherService(reloadCoordinator, resolvePluginDir());
    }

}
