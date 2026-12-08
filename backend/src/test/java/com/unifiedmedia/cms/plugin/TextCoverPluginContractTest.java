package com.unifiedmedia.cms.plugin;

import com.unifiedmedia.cms.content.cover.*;
import com.unifiedmedia.cms.pipeline.spi.*;
import com.unifiedmedia.cms.product.OrganizerSourceRegistry;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import java.nio.file.*;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;

class TextCoverPluginContractTest {
    @TempDir Path root;
    @Test void independentJarDiscoveryReloadAndRemovalNeverFallBackToHost()throws Exception{
        Path jar=Path.of("../plugins/text-cover/target/text-cover-1.2.0.jar").toAbsolutePath().normalize();assertTrue(Files.isRegularFile(jar));
        Files.copy(jar,root.resolve(jar.getFileName()));
        var manager=new Pf4jPluginManager(root);
        try{
            manager.loadAllPlugins();
            var discovered=new OrganizerSourceRegistry(manager).extensions();assertEquals(1,discovered.size());
            assertTrue(discovered.get(0).image());assertEquals("text-cover",discovered.get(0).pluginId());
            assertEquals("text-cover",manager.captureBookPluginCatalog().get(0).descriptor().getPluginId());
            var rendering=new BookCoverRenderer(manager);UUID seed=UUID.randomUUID();
            assertInstanceOf(com.unifiedmedia.cms.organizer.spi.BookImagePlugin.class,manager.captureBookImages().get("TextCoverNode").plugin());
            var frozen=rendering.freeze(CoverStyleSettings.defaults());assertEquals("text-cover",frozen.recipe().pluginId());
            var original=rendering.render("Book","Author",seed,frozen);assertTrue(original.length>1000);
            manager.reloadAllPlugins();assertArrayEquals(original,rendering.render("Book","Author",seed,frozen));
            var mismatch=frozen.withRecipe(new GeneratedImageRecipe("text-cover","9.9.9","TextCoverNode",frozen.recipe().parameters()));
            assertThrows(IllegalStateException.class,()->rendering.render("Book","Author",seed,mismatch));
            manager.stopPlugin("text-cover");
            assertThrows(IllegalStateException.class,()->rendering.render("Book","Author",seed,frozen));
        }finally{manager.stopPlugins();manager.unloadPlugins();manager.cleanupSnapshots();}
    }
}
