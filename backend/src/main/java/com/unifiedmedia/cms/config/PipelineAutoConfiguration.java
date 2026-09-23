package com.unifiedmedia.cms.config;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.unifiedmedia.cms.pipeline.loaders.BookDetailLoader;
import com.unifiedmedia.cms.pipeline.nodes.io.ArchiveNode;
import com.unifiedmedia.cms.pipeline.nodes.scraper.DoubanScraperNode;
import com.unifiedmedia.cms.plugin.NodeRegistry;
import com.unifiedmedia.cms.plugin.Pf4jPluginManager;
import com.unifiedmedia.cms.plugin.PluginController;
import com.unifiedmedia.cms.plugin.PluginWatcherService;
import com.unifiedmedia.cms.plugin.SearchProviderRegistry;
import com.unifiedmedia.cms.repository.BookDetailRepository;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.nio.file.Path;

@Configuration
public class PipelineAutoConfiguration {

    @Value("${cms.plugin.dir:./plugins}")
    private String pluginDirPath;

    private boolean isDevMode() {
        return "development".equalsIgnoreCase(System.getProperty("pf4j.mode", "deployment"));
    }

    private Path resolvePluginDir() {
        Path dir;
        if (isDevMode()) {
            dir = Path.of(System.getProperty("user.dir"), "..", "plugins").toAbsolutePath().normalize();
        } else {
            dir = Path.of(pluginDirPath).toAbsolutePath().normalize();
        }
        try {
            if (!java.nio.file.Files.exists(dir)) java.nio.file.Files.createDirectories(dir);
        } catch (java.io.IOException e) { throw new RuntimeException("Cannot create plugin dir: " + dir, e); }
        return dir;
    }

    // ── Registry ──
    @Bean
    public NodeRegistry nodeRegistry() { return new NodeRegistry(); }

    @Bean
    public SearchProviderRegistry searchProviderRegistry() { return new SearchProviderRegistry(); }


    // ── Loaders ──
    @Bean
    public BookDetailLoader bookDetailLoader(BookDetailRepository repo) { return new BookDetailLoader(repo); }

    // ── PF4J Plugin Manager ──
    @Bean
    public Pf4jPluginManager pf4jPluginManager(NodeRegistry registry, SearchProviderRegistry searchProviderRegistry) {
        Pf4jPluginManager pm = new Pf4jPluginManager(resolvePluginDir(), registry);
        pm.setSearchProviderRegistry(searchProviderRegistry);
        pm.loadAllPlugins();
        return pm;
    }

    @Bean
    public PluginWatcherService pluginWatcherService(Pf4jPluginManager pm) throws Exception {
        return new PluginWatcherService(pm, resolvePluginDir());
    }

    @Bean
    public PluginController pluginController(NodeRegistry registry, Pf4jPluginManager pm) {
        return new PluginController(registry, pm);
    }

    // ── Built-in Nodes ──
    @Bean public ArchiveNode archiveNode(NodeRegistry r) {
        var n = new ArchiveNode(); r.registerBuiltIn(n); return n; }
    @Bean public DoubanScraperNode doubanScraperNode(NodeRegistry r) {
        var n = new DoubanScraperNode(); r.registerBuiltIn(n); return n; }
    // LlmAnalyzerNode 已迁移至 plugins/llm-analyzer 插件（BookTextAnalyzerNode）
    // 其余节点已迁移至插件 JAR，由 PF4J 加载
}
