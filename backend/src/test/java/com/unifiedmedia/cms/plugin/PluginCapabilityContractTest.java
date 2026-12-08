package com.unifiedmedia.cms.plugin;

import com.unifiedmedia.cms.pipeline.spi.*;
import com.unifiedmedia.cms.pipeline.core.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import javax.tools.ToolProvider;
import java.nio.file.*;
import java.util.*;
import java.util.jar.*;
import static org.junit.jupiter.api.Assertions.*;

/** Build an independently compiled fixture JAR; do not add it to production plugin modules. */
class PluginCapabilityContractTest {
    @TempDir Path root;
    @Test void independentJarDiscoversSearchAndReceivesOwnerBoundAiAcrossReload() throws Exception {
        Path source=Files.createDirectories(root.resolve("source/fixture")),classes=Files.createDirectories(root.resolve("classes")),plugins=Files.createDirectories(root.resolve("plugins"));
        Path web=source.resolve("Web.java"),ai=source.resolve("Consumer.java"),extension=source.resolve("Enrichment.java"),metadata=source.resolve("Source.java");
        Path pixels=source.resolve("Pixels.java");
        Files.writeString(pixels,"""
            package fixture;
            import java.util.*;
            import com.unifiedmedia.cms.pipeline.spi.*;
            import com.unifiedmedia.cms.pipeline.core.*;
            public final class Pixels implements com.unifiedmedia.cms.organizer.spi.BookImagePlugin {
                public String recipeId(){return "IndependentPixels";}
                public List<ConfigFieldDef> configuration(){return getConfigSchema();}
                public void validateConfiguration(Map<String,Object> parameters){}
                public com.unifiedmedia.cms.organizer.spi.BookExtension.Declaration declaration(){return new com.unifiedmedia.cms.organizer.spi.BookExtension.Declaration("extension.fixture-extension.pixels","Independent image","Local image",Set.of());}
                public List<ConfigFieldDef> getConfigSchema(){return List.of(ConfigFieldDef.select("theme","Theme","navy",List.of("navy","cream")));}
                public Image render(Request request){return new Image(Base64.getDecoder().decode("iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAQAAAC1HAwCAAAAC0lEQVR42mP8/x8AAwMCAO+jvXkAAAAASUVORK5CYII="),1,1);}
            }
            """);
        Files.writeString(metadata,"""
            package fixture;
            import java.util.*;
            import com.unifiedmedia.cms.pipeline.spi.*;
            import com.unifiedmedia.cms.pipeline.core.*;
            public final class Source implements com.unifiedmedia.cms.organizer.spi.BookMetadataPlugin {
                public Declaration declaration(){return new Declaration("IndependentSource","Independent source",false,
                    new PluginConfigurationSpec(List.of(ConfigFieldDef.url("endpoint","Instance URL",""),ConfigFieldDef.secret("token","Token")),Set.of("endpoint")),Set.of());}
                public String sourceId(){return "fixture-source";}
                public Result lookup(Input input){throw new AssertionError("No lookup during registration");}
            }
            """);
        Files.writeString(extension,"""
            package fixture;
            import java.util.*;
            import com.unifiedmedia.cms.pipeline.spi.*;
            import com.unifiedmedia.cms.pipeline.core.*;
            public final class Enrichment implements com.unifiedmedia.cms.organizer.spi.BookSupplementPlugin {
                public Declaration declaration(){return new Declaration("extension.fixture-extension.independent","Independent","Search dependency",Set.of(Requirement.WEB_SEARCH));}
                public com.unifiedmedia.cms.organizer.spi.BookPluginSettings settings(){return new com.unifiedmedia.cms.organizer.spi.BookPluginSettings("IndependentEnrichment",new PluginConfigurationSpec(List.of(),Set.of()));}
                public Result supplement(Input input){
                    if(input.search()==null||input.ai()!=null)throw new AssertionError("Declared capabilities only");
                    return new Result(Status.ENRICHED,new EnrichmentResult("fixture",Map.of("summary",new FieldValue("fixture",Confidence.MEDIUM,null,false)),0));
                }
            }
            """);
        Files.writeString(web,"""
            package fixture;
            import java.util.*;
            import com.unifiedmedia.cms.pipeline.spi.*;
            public final class Web implements WebSearchProvider {
                public String id(){return "fixture-extension";}
                public List<String> engines(){return List.of("fixture-engine");}
                public Integer defaultMonthlyRequestLimit(){return 37;}
                public PluginConfigurationSpec configuration(){return new PluginConfigurationSpec(List.of(com.unifiedmedia.cms.pipeline.core.ConfigFieldDef.url("endpoint","Instance URL","")),Set.of("endpoint"));}
                public boolean supportsConnectionCheck(){return true;}
                public AccountInfo checkConnection(byte[] key){return null;}
                public List<Result> search(Query q,byte[] key){return List.of(new Result("Fixture","https://example.org/book","Evidence",List.of()));}
                public List<Result> searchConfigured(Query q,PluginCallConfiguration configuration){return List.of(new Result("Fixture","https://example.org/book",(String)configuration.values().get("endpoint"),List.of()));}
            }
            """);
        Files.writeString(ai,"""
            package fixture;
            import java.util.*;
            import com.unifiedmedia.cms.pipeline.spi.*;
            import com.unifiedmedia.cms.pipeline.core.*;
            public final class Consumer implements ScraperSearchProvider,AiCapabilityAware {
                public AiCapability capability;
                public void setAiCapability(AiCapability value){capability=value;}
                public String getSource(){return "fixture-source";}
                public Set<String> getSupportedMediaTypes(){return Set.of("Book");}
                public List<SearchFieldDef> getSearchFields(){return List.of();}
                public List<ScraperSearchResult> search(ScraperSearchRequest request){return List.of();}
            }
            """);
        String classpath=String.join(java.io.File.pathSeparator,List.of(
                Path.of(WebSearchProvider.class.getProtectionDomain().getCodeSource().getLocation().toURI()).toString(),
                Path.of(org.pf4j.ExtensionPoint.class.getProtectionDomain().getCodeSource().getLocation().toURI()).toString()));
        assertEquals(0,ToolProvider.getSystemJavaCompiler().run(null,null,null,"-proc:none","-classpath",classpath,"-d",classes.toString(),web.toString(),ai.toString(),extension.toString(),metadata.toString(),pixels.toString()));
        try(var jar=new JarOutputStream(Files.newOutputStream(plugins.resolve("fixture.jar")))){
            put(jar,"plugin.properties","plugin.id=fixture-extension\nplugin.version=1.0.0\nplugin.provider=Fixture\nplugin.name=Fixture search\nplugin.description=Contract fixture\n".getBytes(java.nio.charset.StandardCharsets.UTF_8));
            put(jar,"META-INF/extensions.idx","fixture.Web\nfixture.Consumer\nfixture.Enrichment\nfixture.Source\nfixture.Pixels\n".getBytes(java.nio.charset.StandardCharsets.UTF_8));
            for(String name:List.of("Web","Consumer","Enrichment","Source","Pixels"))put(jar,"fixture/"+name+".class",Files.readAllBytes(classes.resolve("fixture/"+name+".class")));
        }
        var searchRegistry=new SearchProviderRegistry();var webRegistry=new WebSearchProviderRegistry();
        var owners=new ArrayList<String>();
        var searchOwners=new ArrayList<String>();
        WebSearchCapability searchCapability=new WebSearchCapability(){public List<Provider> providers(){return List.of();}public Outcome search(String query,Context context,Cancellation cancellation){throw new AssertionError("No search during registration");}};
        AiCapability capability=new AiCapability(){
            public List<Model> models(){return List.of();}
            public Session open(ModelRef model,Context context){throw new AssertionError("No inference during registration");}
        };
        var manager=new Pf4jPluginManager(plugins);
        var declarations=new com.unifiedmedia.cms.product.OrganizerSourceRegistry(manager);
        manager.setSearchProviderRegistry(searchRegistry);manager.setWebSearchProviderRegistry(webRegistry);
        manager.setAiCapabilities(owner->{owners.add(owner);return capability;});
        manager.setSearchCapabilities(owner->{searchOwners.add(owner);return searchCapability;});
        try {
            manager.loadAllPlugins();
            assertEquals(List.of("fixture-extension"),owners);
            assertEquals("extension.fixture-extension.independent",declarations.extensions().get(0).id());
            assertEquals("fixture-extension",declarations.extensions().get(0).pluginId());
            assertEquals("IndependentSource",declarations.current().get(0).nodeType());
            assertEquals(2,declarations.extensions().size());assertTrue(declarations.extensions().get(1).image());
            var images=new com.unifiedmedia.cms.content.cover.BookCoverRenderer(manager);var seed=UUID.randomUUID();
            var recipe=images.recipe("IndependentPixels",seed,Map.of("theme","navy"));
            var style=com.unifiedmedia.cms.content.cover.CoverStyleSettings.defaults().withRecipe(recipe);
            var bitmap=javax.imageio.ImageIO.read(new java.io.ByteArrayInputStream(images.render("Book","Author",seed,style)));
            assertEquals(1,bitmap.getWidth());assertEquals("fixture-extension",recipe.pluginId());assertEquals(Map.of("theme","navy"),recipe.parameters());
            assertTrue(searchOwners.stream().allMatch("fixture-extension"::equals));
            assertTrue(manager.captureBookPluginCatalog().stream().allMatch(entry->entry.descriptor().getNodeTypeIds().isEmpty()));
            var direct=manager.captureBookExtensions().get("extension.fixture-extension.independent");
            assertSame(searchCapability,direct.search());assertNull(direct.ai());
            var supplemented=((com.unifiedmedia.cms.organizer.spi.BookSupplementPlugin)direct.plugin()).supplement(
                new com.unifiedmedia.cms.organizer.spi.BookSupplementPlugin.Input(
                    com.unifiedmedia.cms.pipeline.payload.BookDocument.utf8(MediaFormat.TXT,"book.txt","body"),
                    new OrganizerMetadataView(Map.of(),Set.of(),false),Map.of(),direct.ai(),direct.memo(),direct.search(),
                    new AiCapability.Context(UUID.randomUUID(),UUID.randomUUID(),"fixture"),()->false));
            assertEquals("fixture",supplemented.metadata().fields().get("summary").value());
            try(var configuration=new PluginCallConfiguration(Map.of("endpoint","http://127.0.0.1:9999"),Map.of())){
                assertEquals("http://127.0.0.1:9999",webRegistry.require("fixture-extension").searchConfigured(new WebSearchProvider.Query("Book","fixture-engine",1),configuration).get(0).description());
            }
            assertFalse(declarations.current().get(0).enabledByDefault());
            assertInstanceOf(com.unifiedmedia.cms.organizer.spi.BookSupplementPlugin.class,direct.plugin());
            assertEquals(37,webRegistry.require("fixture-extension").defaultMonthlyRequestLimit());
            assertEquals("1.0.0",webRegistry.entry("fixture-extension").version());
            var consumer=searchRegistry.getAllProviders().stream().filter(p->p.getSource().equals("fixture-source")).findFirst().orElseThrow();
            assertSame(capability,consumer.getClass().getField("capability").get(consumer));
            manager.reloadAllPlugins();
            assertEquals("1.0.0",webRegistry.entry("fixture-extension").version());
            assertEquals("extension.fixture-extension.independent",declarations.extensions().get(0).id());
            assertEquals("IndependentSource",declarations.current().get(0).nodeType());
            assertEquals(List.of("fixture-extension","fixture-extension"),owners);
            assertTrue(searchOwners.stream().allMatch("fixture-extension"::equals));
            var reloaded=searchRegistry.getAllProviders().stream().filter(p->p.getSource().equals("fixture-source")).findFirst().orElseThrow();
            assertSame(capability,reloaded.getClass().getField("capability").get(reloaded));
        }finally{manager.stopPlugins();manager.unloadPlugins();manager.cleanupSnapshots();}
    }
    static void put(JarOutputStream jar,String name,byte[] bytes)throws java.io.IOException{jar.putNextEntry(new JarEntry(name));jar.write(bytes);jar.closeEntry();}
}
