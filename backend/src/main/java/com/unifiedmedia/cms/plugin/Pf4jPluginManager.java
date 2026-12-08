package com.unifiedmedia.cms.plugin;

import com.unifiedmedia.cms.pipeline.spi.ScraperSearchProvider;
import jakarta.annotation.PreDestroy;
import lombok.extern.slf4j.Slf4j;
import org.pf4j.DefaultPluginManager;
import org.pf4j.PluginWrapper;

import java.io.InputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.BasicFileAttributes;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.Set;
import java.util.jar.JarFile;

/**
 * Loads direct business plugins and validates their ownership, settings and manifests before
 * publishing the capability catalog. No graph/node extensions are instantiated or registered.
 */
@Slf4j
public class Pf4jPluginManager extends DefaultPluginManager {

    /** A stale deployment jar must not resurrect the removed AI implementation. */
    @Override public void loadPlugins(){
        super.loadPlugins();
        if(getPlugin("llm-analyzer")!=null){
            unloadPlugin("llm-analyzer");
            log.info("[Plugins] Removed legacy AI analyzer is not loaded; AI business integration is pending");
        }
    }

    private static final Set<String> REQUIRED_MANIFEST_KEYS = Set.of(
            "plugin.id", "plugin.version", "plugin.provider", "plugin.name", "plugin.description");
    private static final Set<String> ALLOWED_MANIFEST_KEYS = Set.of(
            "plugin.id", "plugin.version", "plugin.provider", "plugin.name", "plugin.description", "plugin.class");

    private final Path pluginRoot;
    private final boolean trackLastKnownGood;
    private final Object reloadLock = new Object();
    private volatile Path lastKnownGoodSnapshot;
    private volatile List<BookPluginCatalog.Entry> bookPluginCatalog=List.of();
    public record ToolEntry(String pluginId,String version,com.unifiedmedia.cms.tools.spi.ToolPlugin plugin,com.unifiedmedia.cms.tools.spi.ToolPlugin.Definition definition) { }
    private volatile Map<String,ToolEntry> tools=Map.of();
    public Map<String,ToolEntry> captureTools(){return tools;}
    public List<BookPluginCatalog.Entry> captureBookPluginCatalog() { return bookPluginCatalog; }
    private SearchProviderRegistry searchProviderRegistry;
    private com.unifiedmedia.cms.pipeline.storage.StorageProviderRegistry storageProviders;
    public void setStorageProviders(com.unifiedmedia.cms.pipeline.storage.StorageProviderRegistry registry){this.storageProviders=java.util.Objects.requireNonNull(registry);}

    private WebSearchProviderRegistry webSearchProviderRegistry;
    private java.util.function.Function<String,com.unifiedmedia.cms.pipeline.spi.AiCapability> aiCapabilities;
    private java.util.function.Function<String,com.unifiedmedia.cms.pipeline.spi.WebSearchCapability> searchCapabilities;
    public void setSearchCapabilities(java.util.function.Function<String,com.unifiedmedia.cms.pipeline.spi.WebSearchCapability> capabilities){this.searchCapabilities=java.util.Objects.requireNonNull(capabilities);}
    private java.util.function.Function<String,com.unifiedmedia.cms.pipeline.spi.AiMetadataMemo> aiMetadataMemos;
    public void setAiMetadataMemos(java.util.function.Function<String,com.unifiedmedia.cms.pipeline.spi.AiMetadataMemo> memos){this.aiMetadataMemos=java.util.Objects.requireNonNull(memos);}
    public void setAiCapabilities(java.util.function.Function<String,com.unifiedmedia.cms.pipeline.spi.AiCapability> capabilities){this.aiCapabilities=java.util.Objects.requireNonNull(capabilities);}
    public void setWebSearchProviderRegistry(WebSearchProviderRegistry registry){this.webSearchProviderRegistry=registry;}
    private com.unifiedmedia.cms.pipeline.spi.MetadataLookupCache metadataLookupCache = com.unifiedmedia.cms.pipeline.spi.MetadataLookupCache.none();

    public void setMetadataLookupCache(com.unifiedmedia.cms.pipeline.spi.MetadataLookupCache cache) {
        this.metadataLookupCache = java.util.Objects.requireNonNull(cache);
    }

    public Pf4jPluginManager(Path pluginsDir) {
        this(pluginsDir, true);
    }

    private Pf4jPluginManager(Path pluginsDir, boolean trackLastKnownGood) {
        super(pluginsDir);
        this.pluginRoot = pluginsDir.toAbsolutePath().normalize();
        this.trackLastKnownGood = trackLastKnownGood;
    }

    public void setSearchProviderRegistry(SearchProviderRegistry registry) {
        this.searchProviderRegistry = registry;
    }

    public void loadAllPlugins() {
        loadPlugins();
        startPlugins();
        registerExtensions();
        if (trackLastKnownGood) {
            Path snapshot = snapshotCurrentJars();
            if (snapshot != null) replaceLastKnownGoodSnapshot(snapshot);
        }
    }

    /**
     * PLUGIN-04 安全重载：
     * 1) 对当前磁盘 JAR 做稳定 SHA-256 快照；
     * 2) 在隔离 PF4J manager 中完整预加载/注册验证；
     * 3) 只有预验证通过才切换正式 manager；
     * 4) 业务能力目录在 registerExtensions 最终提交点整批原子替换；
     * 5) 正式切换失败时恢复上一个 last-known-good JAR 集并重新加载。
     */
    int reloadAllPlugins() {
        synchronized (reloadLock) {
            Path candidateSnapshot = prevalidateCurrentPluginSet();
            try {
                stopPlugins();
                unloadPlugins();
                loadPlugins();
                startPlugins();
                registerExtensions();
                if (candidateSnapshot != null) {
                    replaceLastKnownGoodSnapshot(candidateSnapshot);
                    candidateSnapshot = null;
                }
                return getPlugins().size();
            } catch (Exception switchFailure) {
                log.error("[Pf4jPluginManager] Reload switch failed, restoring last-known-good plugin set",
                        switchFailure);
                try {
                    stopPlugins();
                } catch (Exception ignored) {
                    // best effort before unload
                }
                try {
                    unloadPlugins();
                } catch (Exception ignored) {
                    // best effort before restore
                }
                if (lastKnownGoodSnapshot != null) {
                    try {
                        restoreJarSnapshot(lastKnownGoodSnapshot);
                        loadPlugins();
                        startPlugins();
                        registerExtensions();
                    } catch (Exception rollbackFailure) {
                        switchFailure.addSuppressed(rollbackFailure);
                        throw new PluginOperationException(
                                "PLUGIN_RELOAD_ROLLBACK_FAILED",
                                org.springframework.http.HttpStatus.SERVICE_UNAVAILABLE,
                                "插件重新加载失败，且回滚到上一稳定版本失败；请检查插件目录后重启服务",
                                switchFailure);
                    }
                }
                throw new PluginOperationException(
                        "PLUGIN_RELOAD_SWITCH_FAILED",
                        org.springframework.http.HttpStatus.INTERNAL_SERVER_ERROR,
                        "插件重新加载失败，已保留/恢复上一稳定运行视图",
                        switchFailure);
            } finally {
                deleteTreeQuietly(candidateSnapshot);
            }
        }
    }

    private Path prevalidateCurrentPluginSet() {
        Path candidateRoot = snapshotCurrentJars();
        boolean isolatedSnapshot = candidateRoot != null;
        if (!isolatedSnapshot) {
            // development mode 可直接以源码模块目录创建独立 manager；不会修改当前 Registry。
            candidateRoot = pluginRoot;
        }
        Pf4jPluginManager candidate = new Pf4jPluginManager(candidateRoot, false);
        candidate.setSearchProviderRegistry(new SearchProviderRegistry());
        candidate.setWebSearchProviderRegistry(new WebSearchProviderRegistry());
        if(storageProviders!=null)candidate.setStorageProviders(storageProviders.validationCopy());
        try {
            candidate.loadAllPlugins();
            return isolatedSnapshot ? candidateRoot : null;
        } catch (Exception e) {
            if (isolatedSnapshot) deleteTreeQuietly(candidateRoot);
            throw new PluginOperationException(
                    "PLUGIN_RELOAD_PREFLIGHT_FAILED",
                    org.springframework.http.HttpStatus.BAD_REQUEST,
                    "插件预加载校验失败，当前运行版本未切换",
                    e);
        } finally {
            try { candidate.stopPlugins(); } catch (Exception ignored) { }
            try { candidate.unloadPlugins(); } catch (Exception ignored) { }
        }
    }

    /**
     * deployment JAR 快照：复制前后 size/mtime 必须稳定，复制内容 SHA-256 必须一致。
     * 无根路径 JAR（典型 development mode）返回 null。
     */
    private Path snapshotCurrentJars() {
        try {
            if (!Files.isDirectory(pluginRoot)) return null;
            List<Path> jars;
            try (var stream = Files.list(pluginRoot)) {
                jars = stream.filter(Files::isRegularFile)
                        .filter(path -> path.getFileName().toString().toLowerCase(java.util.Locale.ROOT).endsWith(".jar"))
                        .sorted()
                        .toList();
            }
            if (jars.isEmpty()) return null;

            Path snapshot = Files.createTempDirectory("umc-plugin-snapshot-");
            try {
                for (Path source : jars) {
                    validatePluginJar(source);
                    BasicFileAttributes before = Files.readAttributes(source, BasicFileAttributes.class);
                    Path target = snapshot.resolve(source.getFileName().toString());
                    Files.copy(source, target, StandardCopyOption.REPLACE_EXISTING);
                    BasicFileAttributes after = Files.readAttributes(source, BasicFileAttributes.class);
                    if (before.size() != after.size()
                            || !before.lastModifiedTime().equals(after.lastModifiedTime())
                            || !sha256(source).equals(sha256(target))) {
                        throw new IOException("插件 JAR 在快照过程中发生变化: " + source.getFileName());
                    }
                }
                return snapshot;
            } catch (Exception e) {
                deleteTreeQuietly(snapshot);
                throw e;
            }
        } catch (PluginOperationException e) {
            throw e;
        } catch (Exception e) {
            throw new PluginOperationException(
                    "PLUGIN_RELOAD_SNAPSHOT_FAILED",
                    org.springframework.http.HttpStatus.BAD_REQUEST,
                    "无法创建稳定插件 JAR 快照",
                    e);
        }
    }

    private static void validatePluginJar(Path jarPath) throws IOException {
        try (JarFile jar = new JarFile(jarPath.toFile(), true)) {
            if (jar.getJarEntry("plugin.properties") == null) {
                throw new IOException("插件 JAR 缺少 plugin.properties: " + jarPath.getFileName());
            }
        }
    }

    private void restoreJarSnapshot(Path snapshot) throws IOException {
        try (var stream = Files.list(pluginRoot)) {
            for (Path path : stream.filter(Files::isRegularFile)
                    .filter(p -> p.getFileName().toString().toLowerCase(java.util.Locale.ROOT).endsWith(".jar"))
                    .toList()) {
                Files.deleteIfExists(path);
            }
        }
        try (var stream = Files.list(snapshot)) {
            for (Path source : stream.filter(Files::isRegularFile).toList()) {
                Files.copy(source, pluginRoot.resolve(source.getFileName()),
                        StandardCopyOption.REPLACE_EXISTING);
            }
        }
    }

    private Thread snapshotCleanupHook;

    private synchronized void replaceLastKnownGoodSnapshot(Path snapshot) {
        if (snapshotCleanupHook == null) {
            snapshotCleanupHook = new Thread(this::cleanupSnapshots, "plugin-snapshot-cleanup");
            Runtime.getRuntime().addShutdownHook(snapshotCleanupHook);
        }
        Path previous = lastKnownGoodSnapshot;
        lastKnownGoodSnapshot = snapshot;
        deleteTreeQuietly(previous);
    }

    private static String sha256(Path path) throws Exception {
        MessageDigest digest = MessageDigest.getInstance("SHA-256");
        try (InputStream in = Files.newInputStream(path)) {
            byte[] buffer = new byte[8192];
            int n;
            while ((n = in.read(buffer)) >= 0) {
                if (n > 0) digest.update(buffer, 0, n);
            }
        }
        return java.util.HexFormat.of().formatHex(digest.digest());
    }

    @PreDestroy
    public synchronized void cleanupSnapshots() {
        Path snapshot = lastKnownGoodSnapshot;
        lastKnownGoodSnapshot = null;
        deleteTreeQuietly(snapshot);
        Thread hook=snapshotCleanupHook;
        snapshotCleanupHook=null;
        if(hook!=null&&hook!=Thread.currentThread()) {
            try { Runtime.getRuntime().removeShutdownHook(hook); }
            catch(IllegalStateException ignored) { /* JVM shutdown has already begun. */ }
        }
    }

    private static void deleteTreeQuietly(Path root) {
        if (root == null || !Files.exists(root)) return;
        try (var walk = Files.walk(root)) {
            walk.sorted(java.util.Comparator.reverseOrder()).forEach(path -> {
                try { Files.deleteIfExists(path); } catch (IOException ignored) { }
            });
        } catch (IOException ignored) {
            // temp cleanup only
        }
    }

    /** Direct reader discovery for the fixed workflow, independent of NodeRegistry. */
    public record IdentityCapability(String pluginId,String version,com.unifiedmedia.cms.organizer.spi.BookIdentityPlugin plugin,
                                     com.unifiedmedia.cms.pipeline.spi.AiCapability ai,
                                     com.unifiedmedia.cms.pipeline.spi.AiMetadataMemo memo) {}

    public record ChapterCapability(String pluginId,String version,com.unifiedmedia.cms.organizer.spi.BookChapterPlugin plugin) {}

    public record ConversionCapability(String pluginId,String version,com.unifiedmedia.cms.organizer.spi.BookConversionPlugin plugin) {}

    public synchronized Map<com.unifiedmedia.cms.pipeline.core.MediaFormat,ConversionCapability> captureBookConverters() {
        var result=new java.util.EnumMap<com.unifiedmedia.cms.pipeline.core.MediaFormat,ConversionCapability>(com.unifiedmedia.cms.pipeline.core.MediaFormat.class);
        for(var plugin:getExtensions(com.unifiedmedia.cms.organizer.spi.BookConversionPlugin.class)) {
            if(!plugin.available())continue;
            var owner=whichPlugin(plugin.getClass());
            if(owner==null||owner.getPluginState()!=org.pf4j.PluginState.STARTED)
                throw new PluginMetadataException("转换能力必须属于已启动的插件包");
            var format=plugin.outputFormat();
            if(format==null||format==com.unifiedmedia.cms.pipeline.core.MediaFormat.UNKNOWN
                    ||result.putIfAbsent(format,new ConversionCapability(owner.getPluginId(),owner.getDescriptor().getVersion(),plugin))!=null)
                throw new PluginMetadataException("转换目标格式不能为空或重复");
        }
        return Map.copyOf(result);
    }

    public record MetadataCapability(String pluginId, String version,
                                     com.unifiedmedia.cms.organizer.spi.BookMetadataPlugin plugin) {}

    public record SettingsCapability(String pluginId,String version,
                                     com.unifiedmedia.cms.organizer.spi.BookPluginSettings settings) {}

    public synchronized Map<String,SettingsCapability> captureBookSettings() {
        var result=new LinkedHashMap<String,SettingsCapability>();
        for(var reader:getExtensions(com.unifiedmedia.cms.organizer.spi.BookReaderPlugin.class))
            addBookSettings(result,reader,reader.settings());
        for(var identity:getExtensions(com.unifiedmedia.cms.organizer.spi.BookIdentityPlugin.class))
            addBookSettings(result,identity,identity.settings());
        for(var supplement:getExtensions(com.unifiedmedia.cms.organizer.spi.BookSupplementPlugin.class))
            addBookSettings(result,supplement,supplement.settings());
        for(var image:getExtensions(com.unifiedmedia.cms.organizer.spi.BookImagePlugin.class))
            addBookSettings(result,image,image.settings());
        for(var source:getExtensions(com.unifiedmedia.cms.organizer.spi.BookMetadataPlugin.class)) {
            var declaration=source.declaration();
            addBookSettings(result,source,new com.unifiedmedia.cms.organizer.spi.BookPluginSettings(
                    declaration.configurationId(),declaration.globalConfiguration()));
        }
        return Map.copyOf(result);
    }
    private void addBookSettings(Map<String,SettingsCapability> result,Object extension,
                                 com.unifiedmedia.cms.organizer.spi.BookPluginSettings settings) {
        var owner=whichPlugin(extension.getClass());
        if(owner==null||owner.getPluginState()!=org.pf4j.PluginState.STARTED||settings==null)
            throw new PluginMetadataException("业务配置必须属于已启动的插件包");
        if(result.putIfAbsent(settings.id(),new SettingsCapability(owner.getPluginId(),owner.getDescriptor().getVersion(),settings))!=null)
            throw new PluginMetadataException("插件业务配置标识重复");
    }

    public record ImageCapability(String pluginId, String version,
                                  com.unifiedmedia.cms.organizer.spi.BookImagePlugin plugin) {}

    public record ExtensionCapability(String pluginId, String version,
            com.unifiedmedia.cms.organizer.spi.BookExtension plugin,
            com.unifiedmedia.cms.pipeline.spi.AiCapability ai,
            com.unifiedmedia.cms.pipeline.spi.AiMetadataMemo memo,
            com.unifiedmedia.cms.pipeline.spi.WebSearchCapability search) {}

    public synchronized Map<String,ExtensionCapability> captureBookExtensions() {
        var result = new LinkedHashMap<String,ExtensionCapability>();
        for (var plugin : getExtensions(com.unifiedmedia.cms.organizer.spi.BookExtension.class)) {
            var owner = whichPlugin(plugin.getClass());
            if (owner == null || owner.getPluginState() != org.pf4j.PluginState.STARTED)
                throw new PluginMetadataException("整理扩展必须属于已启动的插件包");
            boolean image = plugin instanceof com.unifiedmedia.cms.organizer.spi.BookImagePlugin;
            boolean supplement = plugin instanceof com.unifiedmedia.cms.organizer.spi.BookSupplementPlugin;
            if (image == supplement) throw new PluginMetadataException("整理扩展必须属于唯一业务阶段");
            var declaration = java.util.Objects.requireNonNull(plugin.declaration());
            var requirements = declaration.requirements();
            boolean needsAi = requirements.contains(com.unifiedmedia.cms.organizer.spi.BookExtension.Requirement.AI);
            boolean needsSearch = requirements.contains(com.unifiedmedia.cms.organizer.spi.BookExtension.Requirement.WEB_SEARCH);
            if (image && !requirements.isEmpty()) throw new PluginMetadataException("本地图片扩展不接受在线能力");
            var schema = plugin.settings().schema();
            if (schema.fields().stream().anyMatch(field -> field.sensitive())
                    || needsAi != schema.fields().stream().anyMatch(field -> "ai_model".equals(field.type())))
                throw new PluginMetadataException("扩展配置与公共能力声明不一致");
            String id = owner.getPluginId();
            var capability = new ExtensionCapability(id, owner.getDescriptor().getVersion(), plugin,
                    needsAi && aiCapabilities != null ? aiCapabilities.apply(id) : null,
                    needsAi && aiMetadataMemos != null ? aiMetadataMemos.apply(id) : null,
                    needsSearch && searchCapabilities != null ? searchCapabilities.apply(id) : null);
            if (result.putIfAbsent(declaration.id(), capability) != null)
                throw new PluginMetadataException("整理扩展标识重复");
        }
        return Map.copyOf(result);
    }

    public synchronized Map<String, ImageCapability> captureBookImages() {
        Map<String, ImageCapability> images = new LinkedHashMap<>();
        for (var plugin : getExtensions(com.unifiedmedia.cms.organizer.spi.BookImagePlugin.class)) {
            var owner = whichPlugin(plugin.getClass());
            if (owner == null || owner.getPluginState() != org.pf4j.PluginState.STARTED)
                throw new PluginMetadataException("图片插件必须属于已启动的插件包");
            String id = plugin.recipeId();
            if (id == null || id.isBlank() || images.putIfAbsent(id,
                    new ImageCapability(owner.getPluginId(), owner.getDescriptor().getVersion(), plugin)) != null)
                throw new PluginMetadataException("图片能力标识不能为空或重复");
            if (plugin.configuration().stream().anyMatch(field -> field.sensitive() || "ai_model".equals(field.type())))
                throw new PluginMetadataException("本地图片插件不接收凭据或模型配置");
            if (!plugin.settings().schema().fields().equals(plugin.configuration()))
                throw new PluginMetadataException("图片插件配置与渲染参数声明不一致");
        }
        return Map.copyOf(images);
    }

    public synchronized Map<String, MetadataCapability> captureBookMetadata() {
        Map<String, MetadataCapability> sources = new LinkedHashMap<>();
        var configurationIds = new java.util.HashSet<String>();
        for (var plugin : getExtensions(com.unifiedmedia.cms.organizer.spi.BookMetadataPlugin.class)) {
            var owner = whichPlugin(plugin.getClass());
            if (owner == null || owner.getPluginState() != org.pf4j.PluginState.STARTED)
                throw new PluginMetadataException("资料来源必须属于已启动的插件包");
            String source = plugin.sourceId();
            if (source == null || !source.matches("[a-z][a-z0-9-]{0,63}") || sources.putIfAbsent(source,
                    new MetadataCapability(owner.getPluginId(), owner.getDescriptor().getVersion(), plugin)) != null)
                throw new PluginMetadataException("资料来源标识不能为空或重复");
            if(plugin.declaration()==null)throw new PluginMetadataException("资料来源缺少业务配置声明");
            if(!configurationIds.add(plugin.declaration().configurationId()))
                throw new PluginMetadataException("资料来源配置标识重复");
        }
        return Map.copyOf(sources);
    }

    public record AuthorCapability(String pluginId,String version,com.unifiedmedia.cms.organizer.spi.AuthorProfileProvider provider) {}
    public synchronized Map<String,AuthorCapability> captureAuthorProfiles() {
        var sources=captureBookMetadata();var result=new LinkedHashMap<String,AuthorCapability>();
        for(var provider:getExtensions(com.unifiedmedia.cms.organizer.spi.AuthorProfileProvider.class)) {
            var owner=whichPlugin(provider.getClass());var source=sources.get(provider.sourceId());
            if(owner==null||owner.getPluginState()!=org.pf4j.PluginState.STARTED||source==null
                    ||!source.pluginId().equals(owner.getPluginId())||!source.version().equals(owner.getDescriptor().getVersion())
                    ||result.putIfAbsent(provider.sourceId(),new AuthorCapability(owner.getPluginId(),source.version(),provider))!=null)
                throw new PluginMetadataException("作者资料提供方必须唯一且属于对应作品来源插件");
        }
        return Map.copyOf(result);
    }

    public synchronized ChapterCapability requireBookChapters() {
        var candidates=getExtensions(com.unifiedmedia.cms.organizer.spi.BookChapterPlugin.class);
        if(candidates.size()!=1)throw new PluginMetadataException("必须有唯一的图书目录提取插件");
        var plugin=candidates.get(0);var owner=whichPlugin(plugin.getClass());
        if(owner==null||owner.getPluginState()!=org.pf4j.PluginState.STARTED)
            throw new PluginMetadataException("目录提取插件必须属于已启动的插件包");
        return new ChapterCapability(owner.getPluginId(),owner.getDescriptor().getVersion(),plugin);
    }

    public synchronized List<IdentityCapability> captureBookIdentities() {
        var result=new ArrayList<IdentityCapability>();
        var formats=new java.util.HashSet<com.unifiedmedia.cms.pipeline.core.MediaFormat>();
        for(var plugin:getExtensions(com.unifiedmedia.cms.organizer.spi.BookIdentityPlugin.class)) {
            var owner=whichPlugin(plugin.getClass());
            if(owner==null||owner.getPluginState()!=org.pf4j.PluginState.STARTED)
                throw new PluginMetadataException("基础信息插件必须属于已启动的插件包");
            if(plugin.formats()==null||plugin.formats().isEmpty()
                    ||plugin.formats().stream().anyMatch(format->format==null||!formats.add(format)))
                throw new PluginMetadataException("基础信息插件格式声明为空或重复");
            result.add(new IdentityCapability(owner.getPluginId(),owner.getDescriptor().getVersion(),plugin,
                    aiCapabilities==null?null:aiCapabilities.apply(owner.getPluginId()),
                    aiMetadataMemos==null?null:aiMetadataMemos.apply(owner.getPluginId())));
        }
        return List.copyOf(result);
    }

    public synchronized IdentityCapability requireBookIdentity(com.unifiedmedia.cms.pipeline.core.MediaFormat format) {
        return captureBookIdentities().stream().filter(capability->capability.plugin().formats().contains(format))
                .findFirst().orElseThrow(()->new PluginMetadataException("该格式必须有唯一基础信息提取插件"));
    }

    public synchronized com.unifiedmedia.cms.organizer.spi.BookReaderCatalog captureBookReaders() {
        var entries=new ArrayList<com.unifiedmedia.cms.organizer.spi.BookReaderCatalog.Entry>();
        for(var reader:getExtensions(com.unifiedmedia.cms.organizer.spi.BookReaderPlugin.class)) {
            if(!reader.available())continue;
            var owner=whichPlugin(reader.getClass());
            if(owner==null||owner.getPluginState()!=org.pf4j.PluginState.STARTED)
                throw new PluginMetadataException("读取插件必须属于已启动的插件包");
            entries.add(new com.unifiedmedia.cms.organizer.spi.BookReaderCatalog.Entry(
                    owner.getPluginId(),owner.getDescriptor().getVersion(),reader));
        }
        return new com.unifiedmedia.cms.organizer.spi.BookReaderCatalog(entries);
    }

    private void registerExtensions() {
        var nextTools=new LinkedHashMap<String,ToolEntry>();
        for(var tool:getExtensions(com.unifiedmedia.cms.tools.spi.ToolPlugin.class)){
            var owner=whichPlugin(tool.getClass());var definition=tool.definition();
            if(owner==null||owner.getPluginState()!=org.pf4j.PluginState.STARTED||!owner.getPluginId().equals(definition.id())
                    ||nextTools.putIfAbsent(definition.id(),new ToolEntry(owner.getPluginId(),owner.getDescriptor().getVersion(),tool,definition))!=null)
                throw new PluginMetadataException("工具插件的归属或标识不合法");
        }
        captureBookReaders(); // Validate direct stage capabilities before publishing any registrations.
        captureBookIdentities();
        captureBookMetadata();
        captureAuthorProfiles();
        captureBookImages();
        captureBookConverters();
        captureBookExtensions();
        captureBookSettings();
        var businessCapabilities=BookPluginCatalog.discover(this);
        for(var tool:nextTools.values()){
            var capabilities=new ArrayList<>(businessCapabilities.getOrDefault(tool.pluginId(),List.of()));
            capabilities.add(new BookPluginCatalog.Capability(tool.definition().id(),tool.definition().name(),"tool",false,null));
            var replacement=new LinkedHashMap<>(businessCapabilities);replacement.put(tool.pluginId(),capabilities);businessCapabilities=Map.copyOf(replacement);
        }
        var storageExtensions=new ArrayList<com.unifiedmedia.cms.pipeline.storage.StorageProviderRegistry.Extension>();
        for(var provider:getExtensions(com.unifiedmedia.cms.storage.spi.StorageProviderPlugin.class)){
            var owner=whichPlugin(provider.getClass());
            if(owner==null||owner.getPluginState()!=org.pf4j.PluginState.STARTED)throw new PluginMetadataException("存储提供方必须属于已启动的插件包");
            storageExtensions.add(new com.unifiedmedia.cms.pipeline.storage.StorageProviderRegistry.Extension(owner.getPluginId(),owner.getDescriptor().getVersion(),provider,provider.definition()));
        }
        com.unifiedmedia.cms.pipeline.storage.StorageProviderRegistry.validated(storageExtensions);
        if(storageProviders!=null)storageProviders.validateReplacement(storageExtensions);

        var webProviders=new LinkedHashMap<String,com.unifiedmedia.cms.pipeline.spi.WebSearchProvider>();
        for(var provider:getExtensions(com.unifiedmedia.cms.pipeline.spi.WebSearchProvider.class)){
            WebSearchProviderRegistry.validate(provider);
            var owner=whichPlugin(provider.getClass());
            if(owner==null||!owner.getPluginId().equals(provider.id())||provider.engines().isEmpty()
                    ||webProviders.putIfAbsent(provider.id(),provider)!=null)
                throw new PluginMetadataException("互联网搜索扩展的归属或标识不合法");
        }
        Map<String, List<ScraperSearchProvider>> providersByPlugin = new LinkedHashMap<>();
        for (ScraperSearchProvider provider : getExtensions(ScraperSearchProvider.class)) {
            if (provider instanceof com.unifiedmedia.cms.pipeline.spi.MetadataCacheAware aware) aware.setMetadataLookupCache(metadataLookupCache);
            PluginWrapper plugin = whichPlugin(provider.getClass());
            if (plugin == null) {
                throw new PluginMetadataException(
                        "搜索提供者 " + provider.getClass().getName() + " 不属于任何已加载插件");
            }
            if(provider instanceof com.unifiedmedia.cms.pipeline.spi.AiCapabilityAware aware && aiCapabilities!=null)
                aware.setAiCapability(aiCapabilities.apply(plugin.getPluginId()));
            if(provider instanceof com.unifiedmedia.cms.pipeline.spi.WebSearchCapabilityAware aware&&searchCapabilities!=null)
                aware.setWebSearchCapability(searchCapabilities.apply(plugin.getPluginId()));
            providersByPlugin.computeIfAbsent(plugin.getPluginId(), k -> new ArrayList<>()).add(provider);
        }

        List<PluginWrapper> plugins = getPlugins().stream()
                .sorted(java.util.Comparator.comparing(PluginWrapper::getPluginId))
                .toList();
        var catalog=new ArrayList<BookPluginCatalog.Entry>();
        List<ScraperSearchProvider> allProviders = new ArrayList<>();
        var webVersions = new LinkedHashMap<String,String>();

        for (PluginWrapper plugin : plugins) {
            String pluginId = plugin.getPluginId();
            String descriptorVersion = plugin.getDescriptor() != null
                    ? plugin.getDescriptor().getVersion() : null;

            Properties manifest = loadManifest(plugin, pluginId);
            validateManifestSchema(manifest, pluginId);
            String manifestId = requireProperty(manifest, "plugin.id", pluginId);
            if (!pluginId.equals(manifestId)) {
                throw new PluginMetadataException("插件 " + pluginId
                        + " 的 plugin.id 与 PF4J 插件标识不一致");
            }
            String provider = requireProperty(manifest, "plugin.provider", pluginId);
            String name = requireProperty(manifest, "plugin.name", pluginId);
            String description = requireProperty(manifest, "plugin.description", pluginId);
            String version = requireProperty(manifest, "plugin.version", pluginId);
            if (descriptorVersion != null && !descriptorVersion.equals(version)) {
                throw new PluginMetadataException("插件 " + pluginId
                        + " 的 plugin.version 与 PF4J 描述符版本不一致");
            }

            List<ScraperSearchProvider> pluginProviders =
                    providersByPlugin.getOrDefault(pluginId, List.of());
            List<String> searchProviderIds = pluginProviders.stream()
                    .map(ScraperSearchProvider::getSource)
                    .sorted()
                    .toList();
            if(webProviders.containsKey(pluginId)){
                webVersions.put(pluginId,version);
                searchProviderIds=new ArrayList<>(searchProviderIds);searchProviderIds.add("web:"+pluginId);
            }

            PluginDescriptorSnapshot snapshot = new PluginDescriptorSnapshot(
                    pluginId, version, provider, name, description,
                    plugin.getPluginState(), List.of(), searchProviderIds);
            var capabilities=businessCapabilities.getOrDefault(pluginId,List.of());
            if(!capabilities.isEmpty())catalog.add(new BookPluginCatalog.Entry(snapshot,capabilities));
            allProviders.addAll(pluginProviders);
        }

        // SearchProvider source 冲突必须在任何 Registry 提交之前发现。
        Set<String> providerSources = new java.util.LinkedHashSet<>();
        for (ScraperSearchProvider provider : allProviders) {
            if (!providerSources.add(provider.getSource())) {
                throw new PluginMetadataException("搜索提供者 source 冲突: " + provider.getSource());
            }
        }

        // 全部插件和扩展都已校验后才提交；两份 Registry 均以完整集合替换。
        new WebSearchProviderRegistry().replaceAll(webProviders.values(),webVersions);
        if (searchProviderRegistry != null) {
            searchProviderRegistry.replaceAll(allProviders);
        }
        if(webSearchProviderRegistry!=null)webSearchProviderRegistry.replaceAll(webProviders.values(),webVersions);
        if(storageProviders!=null)storageProviders.replaceAll(storageExtensions);
        bookPluginCatalog=List.copyOf(catalog);
        tools=Map.copyOf(nextTools);

        for (var entry : catalog) {
            var d = entry.descriptor();
            log.info("[Pf4jPluginManager] Registered plugin {} ({} v{}): {} business capabilities",
                    d.getPluginId(), d.getName(), d.getVersion(), entry.capabilities().size());
        }
    }

    // ==================== manifest 严格读取 ====================

    private Properties loadManifest(PluginWrapper plugin, String pluginId) {
        try (InputStream is = plugin.getPluginClassLoader().getResourceAsStream("plugin.properties")) {
            if (is == null) {
                throw new PluginMetadataException(
                        "插件 " + pluginId + " 的 JAR 中缺少 plugin.properties");
            }
            Properties props = new Properties();
            props.load(new java.io.InputStreamReader(is, StandardCharsets.UTF_8));
            return props;
        } catch (PluginMetadataException e) {
            throw e;
        } catch (Exception e) {
            throw new PluginMetadataException("插件 " + pluginId + " 的 plugin.properties 读取失败", e);
        }
    }

    static void validateManifestSchema(Properties manifest, String pluginId) {
        if (manifest == null) {
            throw new PluginMetadataException("插件 " + pluginId + " 的 plugin.properties 为空");
        }
        for (String key : manifest.stringPropertyNames()) {
            if (!ALLOWED_MANIFEST_KEYS.contains(key)) {
                throw new PluginMetadataException("插件 " + pluginId
                        + " 的 plugin.properties 含未知字段: " + key);
            }
        }
        for (String key : REQUIRED_MANIFEST_KEYS) {
            String value = manifest.getProperty(key);
            if (value == null || value.isBlank()) {
                throw new PluginMetadataException("插件 " + pluginId
                        + " 的 plugin.properties 缺少 " + key);
            }
        }
        String pluginClass = manifest.getProperty("plugin.class");
        if (pluginClass != null && pluginClass.isBlank()) {
            throw new PluginMetadataException("插件 " + pluginId
                    + " 的 plugin.properties 中 plugin.class 不能为空白");
        }
    }

    private String requireProperty(Properties manifest, String key, String pluginId) {
        String value = manifest.getProperty(key);
        if (value == null || value.isBlank()) {
            throw new PluginMetadataException("插件 " + pluginId + " 的 plugin.properties 缺少 " + key);
        }
        return value.trim();
    }
}
