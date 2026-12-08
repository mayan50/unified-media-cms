package com.unifiedmedia.cms.product;

import com.unifiedmedia.cms.pipeline.core.*;
import com.unifiedmedia.cms.plugin.*;
import org.junit.jupiter.api.Test;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class OrganizerSourceRegistryTest {
    @Test void addedSourceIsDiscoverableDisabledUntilExplicitlySelectedAndUsesDeclaredBinding() {
        var plugins=mock(Pf4jPluginManager.class);
        var reader=mock(com.unifiedmedia.cms.organizer.spi.BookReaderPlugin.class);
        when(reader.formats()).thenReturn(Set.of(MediaFormat.TXT));
        var readers=new com.unifiedmedia.cms.organizer.spi.BookReaderCatalog(List.of(
                new com.unifiedmedia.cms.organizer.spi.BookReaderCatalog.Entry("extra-plugin","1.0.0",reader)));
        when(plugins.captureBookReaders()).thenReturn(readers);
        var direct=mock(com.unifiedmedia.cms.organizer.spi.BookMetadataPlugin.class);
        when(direct.declaration()).thenReturn(new com.unifiedmedia.cms.organizer.spi.BookMetadataPlugin.Declaration(
                "AdditionalBookSource","额外来源",false,new com.unifiedmedia.cms.pipeline.spi.PluginConfigurationSpec(List.of(ConfigFieldDef.sourcePriority()),Set.of()),Set.of()));
        when(plugins.captureBookMetadata()).thenReturn(Map.of("fixture",new Pf4jPluginManager.MetadataCapability("extra-plugin","1.0.0",direct)));
        var registry=new OrganizerSourceRegistry(plugins);var source=registry.current().get(0);
        assertEquals("metadata.extra-plugin.fixture",source.capabilityId());assertFalse(source.enabledByDefault());assertFalse(source.hasCover());
        var catalog=new BuiltInProductCatalog(registry);
        assertFalse((Boolean)catalog.normalizeOptions(Map.of()).get(source.capabilityId()));
        var selected=catalog.normalizeOptions(Map.of(source.capabilityId(),true,"retries",5));
        assertEquals(true,selected.get(source.capabilityId()));
        assertEquals(5,selected.get("retries"));
        assertTrue(catalog.find("novel-organizer").orElseThrow().components().stream().flatMap(c->c.features().stream()).anyMatch(f->f.id().equals("fixture")));
        assertEquals(1,registry.current().size()); // Direct source discovery does not depend on graph registration.
        when(plugins.captureBookMetadata()).thenReturn(Map.of());
        assertTrue(registry.current().isEmpty());
        assertThrows(IllegalArgumentException.class,()->catalog.normalizeOptions(Map.of(source.capabilityId(),true)));
    }
    @Test void productFormatsComeOnlyFromDirectReadersWithoutNodeRegistration() {
        var plugins=mock(Pf4jPluginManager.class);
        var reader=mock(com.unifiedmedia.cms.organizer.spi.BookReaderPlugin.class);
        when(reader.formats()).thenReturn(Set.of(MediaFormat.EPUB));
        var readers=new com.unifiedmedia.cms.organizer.spi.BookReaderCatalog(List.of(
                new com.unifiedmedia.cms.organizer.spi.BookReaderCatalog.Entry("direct-reader","1",reader)));
        when(plugins.captureBookReaders()).thenReturn(readers);
        var catalog=new BuiltInProductCatalog(new OrganizerSourceRegistry(plugins));
        assertEquals(Set.of(MediaFormat.EPUB),catalog.inputFormats());
        when(plugins.captureBookReaders()).thenReturn(new com.unifiedmedia.cms.organizer.spi.BookReaderCatalog(List.of()));
        assertTrue(catalog.inputFormats().isEmpty());
    }
    @Test void sharedIdentityAcrossFormatsAppearsOnceWithoutInspectingNodes() {
        var plugins=mock(Pf4jPluginManager.class);
        var reader=mock(com.unifiedmedia.cms.organizer.spi.BookReaderPlugin.class);
        when(reader.formats()).thenReturn(Set.of(MediaFormat.TXT,MediaFormat.EPUB));
        var readers=new com.unifiedmedia.cms.organizer.spi.BookReaderCatalog(List.of(
                new com.unifiedmedia.cms.organizer.spi.BookReaderCatalog.Entry("reader","1",reader)));
        when(plugins.captureBookReaders()).thenReturn(readers);
        var identity=mock(com.unifiedmedia.cms.organizer.spi.BookIdentityPlugin.class);
        when(identity.settings()).thenReturn(new com.unifiedmedia.cms.organizer.spi.BookPluginSettings("Identity",
                new com.unifiedmedia.cms.pipeline.spi.PluginConfigurationSpec(List.of(),Set.of())));
        when(plugins.captureBookIdentities()).thenReturn(List.of(new Pf4jPluginManager.IdentityCapability("identity","1",identity,null,null)));
        var result=new OrganizerSourceRegistry(plugins).identities();
        assertEquals(1,result.size());assertEquals("identity",result.get(0).pluginId());
        when(plugins.captureBookIdentities()).thenReturn(List.of());
        assertTrue(new OrganizerSourceRegistry(plugins).identities().isEmpty());
    }
    @Test void emptyReaderFormatsAreRejected() {
        var reader=mock(com.unifiedmedia.cms.organizer.spi.BookReaderPlugin.class);
        when(reader.formats()).thenReturn(Set.of());
        assertThrows(IllegalArgumentException.class,()->new com.unifiedmedia.cms.organizer.spi.BookReaderCatalog(List.of(
                new com.unifiedmedia.cms.organizer.spi.BookReaderCatalog.Entry("reader","1",reader))));
    }
    @Test void duplicateFormatCannotBreakExistingImmutableCatalog() {
        var first=mock(com.unifiedmedia.cms.organizer.spi.BookReaderPlugin.class);
        var second=mock(com.unifiedmedia.cms.organizer.spi.BookReaderPlugin.class);
        when(first.formats()).thenReturn(Set.of(MediaFormat.TXT));
        when(second.formats()).thenReturn(Set.of(MediaFormat.TXT));
        var owner=new com.unifiedmedia.cms.organizer.spi.BookReaderCatalog.Entry("reader","1",first);
        var catalog=new com.unifiedmedia.cms.organizer.spi.BookReaderCatalog(List.of(owner));
        assertThrows(IllegalArgumentException.class,()->new com.unifiedmedia.cms.organizer.spi.BookReaderCatalog(List.of(
                owner,new com.unifiedmedia.cms.organizer.spi.BookReaderCatalog.Entry("second","1",second))));
        assertSame(owner,catalog.require(MediaFormat.TXT));
        assertEquals(Set.of(MediaFormat.TXT),catalog.formats());
    }
}
