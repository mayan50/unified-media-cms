package com.unifiedmedia.cms.organizer.spi;

import com.unifiedmedia.cms.pipeline.core.ConfigFieldDef;
import com.unifiedmedia.cms.pipeline.spi.PluginConfigurationSpec;
import org.junit.jupiter.api.Test;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;

class BookMetadataDeclarationTest {
    @Test void declarationRequiresNamedDeclaredTaskFieldsAndCopiesCollections() {
        var keys=new HashSet<>(Set.of("externalId"));
        var spec=new PluginConfigurationSpec(List.of(ConfigFieldDef.text("externalId","作品标识","")),Set.of());
        var declaration=new BookMetadataPlugin.Declaration("source","资料源",true,spec,keys);
        keys.clear();assertEquals(Set.of("externalId"),declaration.taskOnlyKeys());
        assertThrows(UnsupportedOperationException.class,()->declaration.taskOnlyKeys().clear());
        assertThrows(IllegalArgumentException.class,()->new BookMetadataPlugin.Declaration("source","",true,spec,Set.of()));
        assertThrows(IllegalArgumentException.class,()->new BookMetadataPlugin.Declaration("source","资料源",true,spec,Set.of("undeclared")));
        assertTrue(declaration.globalConfiguration().fields().isEmpty());
        assertThrows(IllegalArgumentException.class,()->new BookMetadataPlugin.Declaration("../source","资料源",true,spec,Set.of()));
    }
    @Test void credentialsCannotBecomeOrdinaryConfigurationValues() {
        var spec=new PluginConfigurationSpec(List.of(ConfigFieldDef.secret("cookie","Cookie"),ConfigFieldDef.sourcePriority()),Set.of());
        var declaration=new BookMetadataPlugin.Declaration("source","资料源",true,spec,Set.of());
        assertFalse(declaration.configuration().values(Map.of()).containsKey("cookie"));
        assertThrows(IllegalArgumentException.class,()->declaration.configuration().values(Map.of("cookie","secret")));
        assertThrows(IllegalArgumentException.class,()->declaration.configuration().values(Map.of("sourcePriority",1001)));
    }
}
