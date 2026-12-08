package com.unifiedmedia.cms.plugin;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.pf4j.DefaultPluginManager;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * 真实插件 PF4J 加载测试，清单以源码模块为准（含独立互联网搜索插件）。
 * <p>
 * 隔离输入：从各插件模块本轮构建产物 {@code plugins/<id>/target/*.jar} 复制到临时目录，
 * 不依赖 {@code backend/plugins/} 中可能陈旧的 JAR。加载后验证注册、所有权与描述快照。
 * 若发现无源码旧插件被意外打包，本测试将失败（数量断言 + ID 断言）。
 * 结束后删除临时目录（仅本次测试创建）。
 */
class Pf4jRealPluginLoadTest {

    private static List<String> expectedPlugins;

    private static Properties sourceManifest(String id) throws IOException {
        var properties=new Properties();
        try(var reader=Files.newBufferedReader(PluginTestCatalog.pluginsDir().resolve(id).resolve("src/main/resources/plugin.properties"))) {
            properties.load(reader);
        }
        return properties;
    }

    private static Path tempDir;
    private static Pf4jPluginManager manager;
    private static SearchProviderRegistry searchRegistry;
    private static WebSearchProviderRegistry webRegistry;
    private static final com.unifiedmedia.cms.pipeline.spi.MetadataLookupCache cacheFixture = com.unifiedmedia.cms.pipeline.spi.MetadataLookupCache.none();

    @BeforeAll
    static void buildIsolatedRuntime() throws IOException {
        tempDir = Files.createTempDirectory("plugin01a-load-test");
        expectedPlugins = PluginTestCatalog.moduleIds();
        boolean any = false;
        for (String id : expectedPlugins) {
            Path moduleTarget = Path.of("..", "plugins", id, "target");
            if (!Files.isDirectory(moduleTarget)) {
                throw new IllegalStateException(
                        "插件 " + id + " 尚未构建（缺少 target/）。请先执行 mvn -f plugins/pom.xml package");
            }
            try (var jarStream = Files.list(moduleTarget)) {
                List<Path> jars = jarStream
                        .filter(p -> {
                            String n = p.getFileName().toString();
                            return n.startsWith(id + "-") && n.endsWith(".jar")
                                    && !n.contains("sources") && !n.contains("tests")
                                    && !n.startsWith("original-");
                        })
                        .toList();
                if (jars.isEmpty()) {
                    throw new IllegalStateException(
                            "插件 " + id + " 的 target 中没有发行 JAR。请先执行 mvn -f plugins/pom.xml package");
                }
                // 取最后一个（Shade 最终产物按文件名排序最靠后）
                List<Path> sorted = jars.stream().sorted(Comparator.comparing(p -> p.getFileName().toString())).toList();
                Path chosen = sorted.get(sorted.size() - 1);
                Files.copy(chosen, tempDir.resolve(chosen.getFileName()));
                any = true;
            }
        }
        assertThat(any).isTrue();

        manager = new Pf4jPluginManager(tempDir);
        searchRegistry = new SearchProviderRegistry();
        manager.setSearchProviderRegistry(searchRegistry);
        webRegistry = new WebSearchProviderRegistry();
        manager.setWebSearchProviderRegistry(webRegistry);
        manager.setMetadataLookupCache(cacheFixture);
        manager.loadAllPlugins(); // 任一插件 manifest/节点非法 → 此处抛异常，测试失败
    }

    @AfterAll
    static void cleanupTempDir() throws IOException {
        if (tempDir != null && Files.exists(tempDir)) {
            try (var walk = Files.walk(tempDir)) {
                walk.sorted(Comparator.reverseOrder()).forEach(p -> {
                    try { Files.delete(p); } catch (IOException ignored) { }
                });
            }
        }
    }

    @Test
    void fixedMetadataStageInvokesLoadedPluginsUsingControlledCacheWithoutNetwork() throws Exception {
        var lookups = new java.util.ArrayList<String>();
        var controlledCache = new com.unifiedmedia.cms.pipeline.spi.MetadataLookupCache() {
            @Override public <T> T getOrLoad(Lookup lookup, Codec<T> codec, java.util.function.Supplier<T> loader) {
                lookups.add(lookup.source() + ":" + lookup.kind());
                try {
                    if (lookup.kind().equals("search")) return codec.decode("[]");
                    if (lookup.source().equals("douban") && lookup.parameters().get("id").equals("42"))
                        return codec.decode("{\"source\":\"douban\",\"externalId\":\"42\",\"title\":\"测试作品\",\"authors\":[\"测试作者\"],\"extraData\":{}}");
                    throw new AssertionError("Unexpected lookup");
                } catch (Exception invalid) { throw new AssertionError(invalid); }
            }
        };
        var stage = new com.unifiedmedia.cms.product.BookMetadataStage(manager);
        var plan = stage.plan(List.of("douban", "jjwxc"));
        var recorded = new java.util.ArrayList<String>();
        var result = stage.execute(plan, source -> new com.unifiedmedia.cms.organizer.spi.BookMetadataPlugin.Input(
                "测试作品", "测试作者", null, source.equals("douban") ? "42" : null,
                controlledCache, () -> null, () -> {}), (source, value) -> recorded.add(source.sourceId()), () -> {});
        assertThat(recorded).containsExactly("douban", "jjwxc");
        assertThat(lookups).containsExactly("douban:detail", "jjwxc:search");
        assertThat(result.sources().get(0).result().fields().get("title").value()).isEqualTo("测试作品");
        assertThat(result.sources().get(1).result().status())
                .isEqualTo(com.unifiedmedia.cms.organizer.spi.BookMetadataPlugin.Status.NOT_FOUND);
        assertThat(result.needsSelection()).isFalse();
    }

    @Test
    void qidianIsLoadedAsBothMetadataAndManualSourceAndUsesHostCache() throws Exception {
        var source=manager.captureBookMetadata().get("qidian");
        assertThat(source.pluginId()).isEqualTo("qidian-scraper");
        assertThat(source.plugin().declaration().configurationId()).isEqualTo("QidianMetadataSource");
        assertThat(searchRegistry.getProvider("qidian")).isPresent();
        var calls=new java.util.ArrayList<String>();
        var cache=new com.unifiedmedia.cms.pipeline.spi.MetadataLookupCache(){
            public <T>T getOrLoad(Lookup lookup,Codec<T> codec,java.util.function.Supplier<T> loader){
                calls.add(lookup.source()+":"+lookup.kind());
                try{return codec.decode("""
                    [{"id":"1209977","title":"斗破苍穹","author":"天蚕土豆","summary":"插件加载测试简介",
                    "cover":"https://bookcover.yuewen.com/example","categories":["异世大陆"],"status":"完结"}]
                    """);}catch(Exception failure){throw new AssertionError(failure);}
            }
        };
        var result=source.plugin().lookup(new com.unifiedmedia.cms.organizer.spi.BookMetadataPlugin.Input(
                "斗破苍穹","天蚕土豆",null,null,cache,()->null,()->{}));
        assertThat(result.status()).isEqualTo(com.unifiedmedia.cms.organizer.spi.BookMetadataPlugin.Status.FOUND);
        assertThat(result.fields().get("categories").value()).isEqualTo(List.of("异世大陆"));
        assertThat(calls).containsExactly("qidian:search","qidian:detail");
    }

    @Test
    void bookwalkerSourceAndItsCodecsWorkAcrossThePluginBoundary() throws Exception {
        var source=manager.captureBookMetadata().get("bookwalker");
        assertThat(source.pluginId()).isEqualTo("bookwalker-scraper");
        assertThat(source.plugin().declaration().configurationId()).isEqualTo("BookwalkerMetadataSource");
        var calls=new java.util.ArrayList<String>();
        var cache=new com.unifiedmedia.cms.pipeline.spi.MetadataLookupCache(){
            public <T>T getOrLoad(Lookup lookup,Codec<T> codec,java.util.function.Supplier<T> loader){
                calls.add(lookup.source()+":"+lookup.kind());
                String json=lookup.kind().equals("search")?"""
                    {"books":[{"id":"148360","title":"GAP粉紅理論【上下】套書不分售(限制級)","authors":["Chaoplanoy"]}],"hasMore":false}
                    """:"""
                    {"id":"148360","title":"GAP粉紅理論【上下】套書不分售(限制級)","summary":"宿主插件测试简介",
                    "cover":"https://taiwan-image.bookwalker.com.tw/example.jpg","authors":["Chaoplanoy"],
                    "translators":["烤鴨的鴨"],"illustrators":[],"categories":["同性愛小說"],"tags":["百合"],
                    "publisher":"三日月","pages":544,"paperIsbn":"9786267152225","ebookIsbn":"9786267152188",
                    "saleDate":"2022年09月30日","audio":false}
                    """;
                try{return codec.decode(json);}catch(Exception failure){throw new AssertionError(failure);}
            }
        };
        var result=source.plugin().lookup(new com.unifiedmedia.cms.organizer.spi.BookMetadataPlugin.Input(
                "粉红理论",null,null,null,cache,()->null,()->{}));
        assertThat(result.status()).isEqualTo(com.unifiedmedia.cms.organizer.spi.BookMetadataPlugin.Status.FOUND);
        assertThat(result.fields()).containsKey("summary").doesNotContainKeys("isbn","publisher","externalIds");
        var provider=searchRegistry.getProvider("bookwalker").orElseThrow();
        ((com.unifiedmedia.cms.pipeline.spi.MetadataCacheAware)provider).setMetadataLookupCache(cache);
        try{
            var matches=provider.search(com.unifiedmedia.cms.pipeline.core.ScraperSearchRequest.builder().title("粉红理论").build());
            assertThat(matches).hasSize(1);assertThat(matches.get(0).getExtraData()).containsEntry("ebookIsbn","9786267152188");
        }finally{((com.unifiedmedia.cms.pipeline.spi.MetadataCacheAware)provider).setMetadataLookupCache(cacheFixture);}
        assertThat(calls).containsExactly("bookwalker:search","bookwalker:detail","bookwalker:search","bookwalker:detail");
    }

    @Test
    void fixedAnalysisDiscoversDirectPluginAndSkipsSatisfiedMetadataWithoutModel() {
        var capability=manager.captureBookExtensions().values().stream()
                .filter(extension->extension.pluginId().equals("book-content-analysis")).findFirst().orElseThrow();
        assertThat(capability.pluginId()).isEqualTo("book-content-analysis");
        assertThat(capability.plugin()).isInstanceOf(com.unifiedmedia.cms.organizer.spi.BookSupplementPlugin.class);
        var result=((com.unifiedmedia.cms.organizer.spi.BookSupplementPlugin)capability.plugin()).supplement(new com.unifiedmedia.cms.organizer.spi.BookSupplementPlugin.Input(
                com.unifiedmedia.cms.pipeline.payload.BookDocument.utf8(com.unifiedmedia.cms.pipeline.core.MediaFormat.TXT,"fixture.txt","正文"),
                new com.unifiedmedia.cms.pipeline.core.OrganizerMetadataView(Map.of("summary","已确认简介"),Set.of(),false),
                Map.of("requiredFields",List.of("summary")),null,null,null,
                new com.unifiedmedia.cms.pipeline.spi.AiCapability.Context(java.util.UUID.randomUUID(),java.util.UUID.randomUUID(),"book-content-analysis"),()->false));
        assertThat(result.status()).isEqualTo(com.unifiedmedia.cms.organizer.spi.BookSupplementPlugin.Status.ALREADY_COMPLETE);
        assertThat(result.metadata()).isNull();
    }

    @Test
    void mainstreamNovelSourcesOwnTheirSettingsAndUseCacheAcrossClassLoaders() throws Exception {
        for (String id:List.of("qimao","fanqie","seventeen-k","zongheng","changpei","qqreading")) {
            var source=manager.captureBookMetadata().get(id);
            assertThat(source.pluginId()).isEqualTo(id+"-scraper");
            var calls=new java.util.ArrayList<String>();
            var cache=new com.unifiedmedia.cms.pipeline.spi.MetadataLookupCache(){
                public <T>T getOrLoad(Lookup lookup,Codec<T> codec,java.util.function.Supplier<T> loader){
                    calls.add(lookup.source()+":"+lookup.kind());
                    String book="{\"id\":\"42\",\"title\":\"测试小说\",\"author\":\"测试作者\",\"summary\":\"插件提供的有据简介\",\"cover\":\"https://example.org/cover.jpg\",\"categories\":[\"玄幻\"],\"tags\":[\"成长\"],\"status\":\"完结\",\"url\":\"https://example.org/book/42\"}";
                    try{return codec.decode(lookup.kind().equals("search")?"{\"books\":["+book+"],\"hasMore\":false}":book);}
                    catch(Exception failure){throw new AssertionError(failure);}
                }
            };
            var result=source.plugin().lookup(new com.unifiedmedia.cms.organizer.spi.BookMetadataPlugin.Input("测试小说","测试作者",null,null,cache,()->null,()->{}));
            assertThat(result.status()).isEqualTo(com.unifiedmedia.cms.organizer.spi.BookMetadataPlugin.Status.FOUND);
            assertThat(result.fields()).containsKeys("summary","categories","tags").doesNotContainKeys("isbn","publisher","wordCount");
            var provider=searchRegistry.getProvider(id).orElseThrow();
            ((com.unifiedmedia.cms.pipeline.spi.MetadataCacheAware)provider).setMetadataLookupCache(cache);
            try{
                var matches=provider.search(com.unifiedmedia.cms.pipeline.core.ScraperSearchRequest.builder().title("测试小说").author("测试作者").build());
                assertThat(matches).hasSize(1);assertThat(matches.get(0).getSource()).isEqualTo(id);
            }finally{((com.unifiedmedia.cms.pipeline.spi.MetadataCacheAware)provider).setMetadataLookupCache(cacheFixture);}
            assertThat(calls).containsExactly(id+":search",id+":detail",id+":search",id+":detail");
        }
    }

    @Test
    void metadataSettingsAndDiscoveryUseRealDirectPlugins() {
        var catalog=new PluginService(org.mockito.Mockito.mock(PluginReloadCoordinator.class),manager).listPlugins();
        assertThat(catalog).extracting(com.unifiedmedia.cms.dto.PluginInfoDTO::getPluginId).doesNotContain("core","router","wait");
        assertThat(catalog.stream().filter(item->item.getPluginId().equals("book-metadata")).findFirst().orElseThrow().getCapabilities())
                .anySatisfy(capability->{assertThat(capability.category()).isEqualTo("extraction");assertThat(capability.configurationId()).isEqualTo("BookIdentityExtractorNode");});
        assertThat(catalog.stream().filter(item->item.getPluginId().equals("text-cover")).findFirst().orElseThrow().getCapabilities())
                .anySatisfy(capability->assertThat(capability.configurationEditor()).isEqualTo("cover-style"));
        var sources=new com.unifiedmedia.cms.product.OrganizerSourceRegistry(manager);
        assertThat(sources.current()).extracting(com.unifiedmedia.cms.product.OrganizerSourceRegistry.Source::id)
                .containsExactly("bookwalker","changpei","commercialpress","douban","fanqie","jjwxc","nlc","openlibrary","qidian","qimao","qqreading","seventeen-k","weread","zongheng");
        var repository=org.mockito.Mockito.mock(com.unifiedmedia.cms.repository.AppSettingRepository.class);
        var settings=org.mockito.Mockito.mock(com.unifiedmedia.cms.service.SettingsService.class);
        var defaults=new NodeDefaultSettingsService(manager,repository,settings,new com.fasterxml.jackson.databind.ObjectMapper(),
                org.mockito.Mockito.mock(com.unifiedmedia.cms.security.resolve.SecretConfigWriteService.class),
                org.mockito.Mockito.mock(com.unifiedmedia.cms.security.resolve.SecretConfigReferenceValidator.class),
                org.mockito.Mockito.mock(com.unifiedmedia.cms.ai.AiPluginModelBindings.class));
        var view=defaults.view("jjwxc-scraper","JjwxcScraperNode");
        assertThat(view.values()).containsEntry("sourcePriority",0).doesNotContainKeys("novelId","cookie");
        assertThat(view.cookie().supported()).isTrue();
        assertThat(defaults.effective("DoubanScraperNode",Map.of())).containsEntry("sourcePriority",0);
        assertThat(defaults.effective("TxtDocumentReaderNode",Map.of())).containsEntry("textEncoding","AUTO");
        assertThat(defaults.view("book-metadata","BookIdentityExtractorNode").fields())
                .extracting(NodeDefaultSettingsService.Field::key).containsExactly("aiModel");
        assertThat(defaults.view("book-content-analysis","BookContentAnalysisNode").fields())
                .extracting(NodeDefaultSettingsService.Field::key).containsExactly("model","requiredFields");
        assertThat(defaults.effective("BookContentAnalysisNode",Map.of()))
                .containsEntry("requiredFields",List.of("summary","tags","categories"));
        assertThatThrownBy(()->defaults.validateProductOverrides("BookContentAnalysisNode",Map.of("requiredFields",List.of("unknown"))))
                .isInstanceOf(IllegalArgumentException.class);
        org.mockito.Mockito.verifyNoInteractions(settings);
    }

    @Test
    void readonlyRecognitionUsesRealPluginsWithoutAnyNodes(@org.junit.jupiter.api.io.TempDir Path samples) throws Exception {
        var path=Files.writeString(samples.resolve("合成测试图书.txt"),"第一章 开始\n这是一份只用于隔离测试的正文。\n");
        var original=Files.readAllBytes(path);
        var node=new com.unifiedmedia.cms.entity.StorageNode();node.setId(java.util.UUID.randomUUID());node.setProviderType("LOCAL");node.setIsReadonly(true);
        var file=com.unifiedmedia.cms.pipeline.core.VfsFile.builder().fileName(path.getFileName().toString()).remotePath(path.toString())
                .size((long)original.length).format(com.unifiedmedia.cms.pipeline.core.MediaFormat.TXT).build();
        var nodes=org.mockito.Mockito.mock(com.unifiedmedia.cms.repository.StorageNodeRepository.class);
        var adapters=org.mockito.Mockito.mock(com.unifiedmedia.cms.pipeline.storage.StorageAdapterRegistry.class);
        var adapter=org.mockito.Mockito.mock(com.unifiedmedia.cms.pipeline.core.StorageAdapter.class);
        var scanner=org.mockito.Mockito.mock(com.unifiedmedia.cms.pipeline.engine.JobSourceScanner.class);
        var temporary=org.mockito.Mockito.mock(com.unifiedmedia.cms.pipeline.spi.TemporaryFileService.class);
        org.mockito.Mockito.when(nodes.findById(node.getId())).thenReturn(java.util.Optional.of(node));
        org.mockito.Mockito.when(adapters.getAdapter("LOCAL")).thenReturn(adapter);
        org.mockito.Mockito.when(scanner.scanFiles(node,path.toString())).thenReturn(List.of(file));
        org.mockito.Mockito.when(adapter.downloadToSandbox(org.mockito.Mockito.same(node),org.mockito.Mockito.same(file),org.mockito.Mockito.anyString())).thenReturn(path);
        var defaults=new NodeDefaultSettingsService(manager,
                org.mockito.Mockito.mock(com.unifiedmedia.cms.repository.AppSettingRepository.class),org.mockito.Mockito.mock(com.unifiedmedia.cms.service.SettingsService.class),
                new com.fasterxml.jackson.databind.ObjectMapper(),org.mockito.Mockito.mock(com.unifiedmedia.cms.security.resolve.SecretConfigWriteService.class),
                org.mockito.Mockito.mock(com.unifiedmedia.cms.security.resolve.SecretConfigReferenceValidator.class),org.mockito.Mockito.mock(com.unifiedmedia.cms.ai.AiPluginModelBindings.class));
        var service=new com.unifiedmedia.cms.product.FileRecognitionService(nodes,adapters,scanner,manager,defaults,temporary);
        var result=service.recognize(new com.unifiedmedia.cms.product.FileRecognitionService.Request(node.getId(),path.toString()));
        assertThat(result.title()).isEqualTo("合成测试图书");
        assertThat(result.contentHash()).isEqualTo(java.util.HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-256").digest(original)));
        assertThat(result.size()).isEqualTo(original.length);assertThat(result.steps()).isEmpty();
        assertThat(Files.readAllBytes(path)).isEqualTo(original);
        org.mockito.Mockito.verify(temporary).releaseWorkspace(org.mockito.Mockito.any());
        org.mockito.Mockito.verify(temporary,org.mockito.Mockito.never()).releaseFile(path);
        org.mockito.Mockito.verify(adapter,org.mockito.Mockito.never()).delete(org.mockito.Mockito.any(),org.mockito.Mockito.any());
    }

    @Test
    void directReaderPluginsAreDiscoveredAndReadWithoutNodeExecution(@org.junit.jupiter.api.io.TempDir Path samples) throws Exception {
        var readers=manager.captureBookReaders();
        assertThat(manager.captureBookMetadata().keySet()).containsExactlyInAnyOrder("bookwalker","changpei","commercialpress","douban","fanqie","jjwxc","nlc","openlibrary","qidian","qimao","qqreading","seventeen-k","weread","zongheng");
        assertThat(manager.captureBookMetadata().get("douban").plugin())
                .isInstanceOf(com.unifiedmedia.cms.organizer.spi.BookMetadataPlugin.class);
        var metadata = manager.captureBookMetadata().get("jjwxc");
        assertThat(metadata).isNotNull();
        assertThat(metadata.pluginId()).isEqualTo("jjwxc-scraper");
        assertThat(metadata.plugin()).isInstanceOf(com.unifiedmedia.cms.organizer.spi.BookMetadataPlugin.class);
        var declaration=metadata.plugin().declaration();
        assertThat(declaration.name()).isEqualTo("晋江文学城");
        assertThat(declaration.providesCover()).isTrue();
        assertThat(declaration.taskOnlyKeys()).containsExactly("novelId");
        assertThat(declaration.configuration().fields()).extracting(com.unifiedmedia.cms.pipeline.core.ConfigFieldDef::key)
                .containsExactly("cookie","novelId","sourcePriority");
        assertThatThrownBy(()->declaration.configuration().values(Map.of("cookie","must-not-enter-ordinary-values")))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> metadata.plugin().lookup(new com.unifiedmedia.cms.organizer.spi.BookMetadataPlugin.Input(
                "作品", null, null, null, com.unifiedmedia.cms.pipeline.spi.MetadataLookupCache.none(),
                () -> { throw new AssertionError("Cancelled lookup must not acquire credentials"); },
                () -> { throw new java.util.concurrent.CancellationException(); })))
                .isInstanceOf(java.util.concurrent.CancellationException.class);
        assertThat(readers.formats()).containsExactlyInAnyOrder(
                com.unifiedmedia.cms.pipeline.core.MediaFormat.TXT,
                com.unifiedmedia.cms.pipeline.core.MediaFormat.EPUB);
        var txt=readers.require(com.unifiedmedia.cms.pipeline.core.MediaFormat.TXT);
        assertThat(txt.pluginId()).isEqualTo("text-reader");
        assertThat(txt.reader()).isInstanceOf(com.unifiedmedia.cms.organizer.spi.BookReaderPlugin.class);
        assertThat(readers.require(com.unifiedmedia.cms.pipeline.core.MediaFormat.EPUB).pluginId()).isEqualTo("epub-parser");
        Path source=samples.resolve("direct-reader-fixture.txt");
        Files.writeString(source,"第一章\n真实插件包读取测试");
        var result=txt.reader().readBook(new com.unifiedmedia.cms.organizer.spi.BookReaderPlugin.Input(
                source,"fixture.txt",null,null,Map.of(),null));
        assertThat(result.document().content()).isEqualTo(Files.readString(source));
        assertThat(result.sourceBytes()).isEqualTo(Files.size(source));
        var stage=new com.unifiedmedia.cms.product.BookInformationStage(manager);
        var plan=stage.plan(com.unifiedmedia.cms.pipeline.core.MediaFormat.TXT);
        var checkpoints=new java.util.concurrent.atomic.AtomicInteger();
        var stageResult=stage.execute(plan,new com.unifiedmedia.cms.organizer.spi.BookReaderPlugin.Input(
                source,"合成作品.txt",null,null,Map.of(),null),Map.of(),null,null,null,read->{},checkpoints::incrementAndGet);
        assertThat(stageResult.identity().fields().get("title").value()).isEqualTo("合成作品");
        assertThat(stageResult.identity().assistance()).isEqualTo("NOT_CONFIGURED");
        assertThat(stageResult.file().sourceHash()).isEqualTo(result.sourceHash());
        assertThat(stageResult.chapters().chapters()).hasSize(1);
        assertThat(stageResult.chapters().sourceDocumentHash()).isEqualTo(stageResult.file().document().contentHash());
        assertThat(checkpoints.get()).isEqualTo(4);
        var changedPlan=new com.unifiedmedia.cms.product.BookInformationStage.Plan(plan.format(),plan.readerPlugin(),
                "unavailable-version",plan.identityPlugin(),plan.identityVersion(),plan.chapterPlugin(),plan.chapterVersion());
        assertThatThrownBy(()->stage.execute(changedPlan,new com.unifiedmedia.cms.organizer.spi.BookReaderPlugin.Input(
                source,"合成作品.txt",null,null,Map.of(),null),Map.of(),null,null,null,read->{},()->{}))
                .isInstanceOf(IllegalStateException.class).hasMessageContaining("版本已变化");
        assertThatThrownBy(()->stage.execute(plan,new com.unifiedmedia.cms.organizer.spi.BookReaderPlugin.Input(
                samples.resolve("must-not-be-opened.txt"),"合成作品.txt",null,null,Map.of(),null),Map.of(),null,null,null,read->{},
                ()->{throw new IllegalStateException("cancelled-before-read");}))
                .isInstanceOf(IllegalStateException.class).hasMessage("cancelled-before-read");
    }

    @Test
    void webSearchPluginsAreIndependentFromScrapersAndWorkflowNodes() {
        assertThat(webRegistry.require("brave-search").engines()).containsExactly("brave");
        assertThat(webRegistry.require("serpapi-search").engines()).containsExactly("google","baidu","bing");
        assertThat(webRegistry.require("serpapi-search").supportsConnectionCheck()).isTrue();
        assertThat(webRegistry.require("brave-search").supportsConnectionCheck()).isTrue();
        assertThat(webRegistry.require("brave-search").connectionCheckConsumesSearch()).isTrue();
        assertThat(searchRegistry.getAllProviders()).noneMatch(p -> p.getSource().equals("brave-search") || p.getSource().equals("serpapi-search"));
    }

    @Test
    void actualSourceExtensionsReceiveSharedMetadataCache() throws Exception {
        int count=0;
        var extensions = new java.util.ArrayList<Object>();
        // PF4J 的再次发现可以新建实例；核对真正交付生产 Registry 的实例。
        extensions.addAll(searchRegistry.getAllProviders());
        for (Object extension:extensions) {
            if (extension instanceof com.unifiedmedia.cms.pipeline.spi.MetadataCacheAware) {
                var field=java.util.stream.Stream.<Class<?>>iterate(extension.getClass(),java.util.Objects::nonNull,Class::getSuperclass)
                        .flatMap(type->java.util.Arrays.stream(type.getDeclaredFields()))
                        .filter(candidate->candidate.getName().equals("metadataCache")).findFirst().orElseThrow();
                field.setAccessible(true);
                assertThat(field.get(extension)).isSameAs(cacheFixture);
                count++;
            }
        }
        assertThat(count).isEqualTo(14);
    }

    @Test
    void realPluginCacheCodecsDoNotPassJacksonAcrossClassLoaders() throws Exception {
        var calls = new java.util.ArrayList<String>();
        com.unifiedmedia.cms.pipeline.spi.MetadataLookupCache cache = new com.unifiedmedia.cms.pipeline.spi.MetadataLookupCache() {
            public <T> T getOrLoad(Lookup lookup, Codec<T> codec, java.util.function.Supplier<T> loader) {
                calls.add(lookup.source() + ":" + lookup.kind());
                try {
                    String json = "detail".equals(lookup.kind())
                            ? "{\"detail\":{\"title\":\"codec fixture\"},\"complete\":true}" : "[]";
                    T value = codec.decode(json);
                    return codec.decode(codec.encode(value));
                } catch (Exception e) { throw new AssertionError("Plugin-local codec round trip failed", e); }
            }
        };
        var provider = searchRegistry.getProvider("jjwxc").orElseThrow();
        var aware = (com.unifiedmedia.cms.pipeline.spi.MetadataCacheAware) provider;
        aware.setMetadataLookupCache(cache);
        try {
            assertThat(provider.search(com.unifiedmedia.cms.pipeline.core.ScraperSearchRequest.builder()
                    .title("codec fixture").build())).isEmpty();
            var loader = provider.getClass().getClassLoader();
            var httpClass = loader.loadClass("com.unifiedmedia.cms.pipeline.nodes.scraper.jjwxc.client.JjwxcHttpClient");
            try (var http = (AutoCloseable) httpClass.getConstructor().newInstance()) {
                var detailClass = loader.loadClass("com.unifiedmedia.cms.pipeline.nodes.scraper.jjwxc.client.JjwxcDetailClient");
                Object detail = detailClass.getConstructor(httpClass, com.unifiedmedia.cms.pipeline.spi.MetadataLookupCache.class)
                        .newInstance(http, cache);
                Object result = detailClass.getMethod("fetchDetail", com.unifiedmedia.cms.pipeline.payload.ScrapeCandidate.class)
                        .invoke(detail, new com.unifiedmedia.cms.pipeline.payload.ScrapeCandidate("jjwxc", "123", "seed", null, null,
                                java.util.List.of(), java.util.List.of(), java.util.Map.of()));
                assertThat(result).isNotNull();
            }
        } finally { aware.setMetadataLookupCache(cacheFixture); }
        var doubanProvider = searchRegistry.getProvider("douban").orElseThrow();
        var providerAware = (com.unifiedmedia.cms.pipeline.spi.MetadataCacheAware) doubanProvider;
        providerAware.setMetadataLookupCache(cache);
        try {
            assertThat(doubanProvider.search(com.unifiedmedia.cms.pipeline.core.ScraperSearchRequest.builder()
                    .title("codec fixture").build())).isEmpty();
        } finally { providerAware.setMetadataLookupCache(cacheFixture); }
        assertThat(calls).containsExactly("jjwxc:search", "jjwxc:detail", "douban:search");
    }

    @Test
    @DisplayName("reactor 中全部插件均被 PF4J 识别并 STARTED")
    void allPluginsLoadedAndStarted() {
        assertThat(manager.getPlugins()).hasSize(expectedPlugins.size());
        for (String id : expectedPlugins) {
            PluginWrapperAssert(id);
        }
    }

    private static void PluginWrapperAssert(String id) {
        var wrapper = manager.getPlugin(id);
        assertThat(wrapper).as(id).isNotNull();
        assertThat(wrapper.getPluginState()).as(id).isEqualTo(org.pf4j.PluginState.STARTED);
    }

    @Test
    @DisplayName("业务插件目录具有真实归属，旧编排插件不进入能力目录")
    void allBusinessCapabilitiesHaveOwnership() {
        var catalog = manager.captureBookPluginCatalog();
        assertThat(catalog).isNotEmpty();
        assertThat(catalog).extracting(entry -> entry.descriptor().getPluginId())
                .doesNotContain("core", "router", "wait");
        for (var entry : catalog) {
            assertThat(expectedPlugins).contains(entry.descriptor().getPluginId());
            assertThat(entry.capabilities()).isNotEmpty();
            assertThat(entry.descriptor().getNodeTypeIds()).isEmpty();
            assertThat(manager.getPlugin(entry.descriptor().getPluginId()).getPluginState())
                    .isEqualTo(org.pf4j.PluginState.STARTED);
        }
    }

    @Test
    @DisplayName("业务目录描述来自插件清单，不依赖节点注册表")
    void descriptorSnapshotsCorrect() throws IOException {
        for (var entry : manager.captureBookPluginCatalog()) {
            var descriptor = entry.descriptor();
            var expected = sourceManifest(descriptor.getPluginId());
            assertThat(descriptor.getName()).isEqualTo(expected.getProperty("plugin.name"));
            assertThat(descriptor.getDescription()).isEqualTo(expected.getProperty("plugin.description"));
            assertThat(descriptor.getVersion()).isEqualTo(expected.getProperty("plugin.version"));
            assertThat(descriptor.getProvider()).isEqualTo(expected.getProperty("plugin.provider"));
            assertThat(descriptor.getState()).isEqualTo(org.pf4j.PluginState.STARTED);
        }
    }

    @Test
    @DisplayName("JAR 内恰好一份根路径 plugin.properties，且无源码目录/旧 JAR 偷读")
    void jarContainsExactlyOneManifest() throws IOException {
        for (String id : expectedPlugins) {
            var wrapper = manager.getPlugin(id);
            try (var is = wrapper.getPluginClassLoader().getResourceAsStream("plugin.properties")) {
                assertThat(is).as(id + " 应含 plugin.properties").isNotNull();
                Properties props = new Properties();
                props.load(new java.io.InputStreamReader(is, java.nio.charset.StandardCharsets.UTF_8));
                assertThat(props.getProperty("plugin.id")).isEqualTo(id);
                assertThat(props.getProperty("plugin.provider")).isEqualTo(sourceManifest(id).getProperty("plugin.provider"));
                assertThat(props.getProperty("plugin.class"))
                        .as(id + " 不应有空 plugin.class")
                        .isNotEqualTo("");
            }
            // 目录扫描：临时目录只含 10 个 JAR（无散置 properties/源码目录）
            try (var files = Files.list(tempDir)) {
                long jarCount = files.filter(p -> p.toString().endsWith(".jar")).count();
                assertThat(jarCount).isEqualTo(expectedPlugins.size());
                try (var all = Files.list(tempDir)) {
                    long nonJar = all.filter(p -> !p.getFileName().toString().endsWith(".jar")).count();
                    assertThat(nonJar).as("临时目录不应有非 JAR 文件").isZero();
                }
            }
        }
    }

    @Test
    @DisplayName("安全 reload 预验证后完整切换全部真实插件")
    void safeReloadAllPlugins() {
        var before = manager.captureBookPluginCatalog().stream().map(entry -> entry.descriptor().getPluginId()).toList();
        int count = manager.reloadAllPlugins();
        assertThat(count).isEqualTo(expectedPlugins.size());
        assertThat(manager.captureBookPluginCatalog()).extracting(entry -> entry.descriptor().getPluginId())
                .containsExactlyElementsOf(before);
    }

    @Test
    @DisplayName("损坏 JAR 在 preflight 阶段失败且旧 Registry 保持完整")
    void brokenJarFailsBeforeRegistrySwitch() throws IOException {
        var before = manager.captureBookPluginCatalog();
        Path broken = tempDir.resolve("broken-plugin-9.9.9.jar");
        try {
            Files.writeString(broken, "not-a-jar");
            assertThatThrownBy(manager::reloadAllPlugins)
                    .isInstanceOfSatisfying(PluginOperationException.class,
                            e -> assertThat(e.getCode()).isEqualTo("PLUGIN_RELOAD_SNAPSHOT_FAILED"));
            assertThat(manager.captureBookPluginCatalog()).isSameAs(before);
        } finally {
            Files.deleteIfExists(broken);
        }
    }

    @Test
    @DisplayName("已删除的 web-search-scraper 不再被加载")
    void noWebSearchPlugin() {
        Set<String> loaded = manager.getPlugins().stream()
                .map(p -> p.getPluginId()).collect(java.util.stream.Collectors.toSet());
        assertThat(loaded).doesNotContain("web-search-scraper");
        assertThat(loaded).doesNotContain("metadata-apply", "rename", "txt-extractor", "video-frame");
    }

}
