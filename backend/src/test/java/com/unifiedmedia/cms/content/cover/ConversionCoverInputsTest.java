package com.unifiedmedia.cms.content.cover;

import com.unifiedmedia.cms.content.BookConversionCoverService;
import com.unifiedmedia.cms.pipeline.core.*;
import com.unifiedmedia.cms.pipeline.payload.ResolvedMetadata;
import org.junit.jupiter.api.Test;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class ConversionCoverInputsTest {
    @Test void layeredStyleSurvivesSnapshotAndProducesIdenticalPixels() {
        var value=new CoverStyleSettings(CoverStyleSettings.Layout.EDITORIAL,CoverStyleSettings.Palette.NAVY_COPPER,null,null,CoverStyleSettings.Composition.DIAGONAL,CoverStyleSettings.Decoration.CORNERS);
        var restored=inputs.fromSnapshot(inputs.snapshot(value));
        assertEquals("DIAGONAL",restored.recipe().parameters().get("coverComposition"));
        assertEquals("CORNERS",restored.recipe().parameters().get("coverDecoration"));
        assertEquals(value,restored.forEditing());
        var real=CoverPluginFixture.renderer();
        assertArrayEquals(real.render("山海之间","林间",version,value),real.render("山海之间","林间",version,restored));
    }
    private final BookConversionCoverService covers = mock(BookConversionCoverService.class);
    private final CoverStyleSettingsService settings = mock(CoverStyleSettingsService.class);
    private final ManagedCoverRendering renderer = mock(ManagedCoverRendering.class);
    private final ConversionCoverInputs inputs = new ConversionCoverInputs(covers, settings, renderer);
    private final UUID asset = UUID.randomUUID(), version = UUID.randomUUID();
    @org.junit.jupiter.api.BeforeEach void wireImageSelection(){
        var selected=mock(OrganizerImageSelection.class);
        org.springframework.test.util.ReflectionTestUtils.setField(inputs,"imageSelection",selected);
        org.springframework.test.util.ReflectionTestUtils.setField(inputs,"generators",CoverPluginFixture.renderer());
        var frozen=CoverPluginFixture.renderer().freeze(CoverStyleSettings.defaults());
        when(selected.selected()).thenReturn(frozen);
    }
    private final ResolvedMetadata metadata = ResolvedMetadata.of(Map.of("title", FieldValue.of("Book", Confidence.HIGH)));

    @Test void newSnapshotsIgnoreRetiredFormatPreferencesButKeepExplicitChoices() {
        var old=new CoverStyleSettings(CoverStyleSettings.Layout.FRAME,CoverStyleSettings.Palette.SAND);
        when(settings.configurationFor("TextCoverNode")).thenReturn(new CoverStyleSettingsService.Configuration(CoverStyleSettings.defaults(),old));
        var common=inputs.snapshot();
        assertEquals("CLASSIC",common.get(ConversionCoverInputs.LAYOUT));
        verify(settings,never()).configurationFor(anyString());
        var explicit=inputs.snapshot(old);
        assertEquals("FRAME",explicit.get(ConversionCoverInputs.LAYOUT));
        assertEquals("SAND",inputs.fromSnapshot(explicit).palette().name());
    }

    @Test void explicitCoverWinsWithoutRenderingOrReadingCurrentDefaults() {
        var cover = new BookConversionCoverService.Cover("managed", "a".repeat(64), "image/png", 20);
        when(covers.describe(asset, version)).thenReturn(cover);
        var input = inputs.resolve(asset, version, metadata, CoverStyleSettings.defaults());
        assertSame(cover, input.explicit()); assertNull(input.generated()); assertEquals(cover.hash(), input.hash());
        verifyNoInteractions(renderer, settings);
    }

    @Test void oldRunWithNoConfigurationDoesNotReadTodaysDefaults() {
        assertNull(inputs.fromSnapshot(Map.of()));
        var input = inputs.resolve(asset, version, metadata, null);
        assertNull(input.hash()); assertNull(input.generated());
        verifyNoInteractions(renderer, settings);
    }

    @Test void generatedLibraryCoverDoesNotDisableFormatStyleOverride() {
        var generated = new BookConversionCoverService.Cover("managed", "a".repeat(64), "image/png", 20, true);
        when(covers.describe(asset, version)).thenReturn(generated);
        when(renderer.render("Book", null, version, CoverStyleSettings.defaults())).thenReturn(new byte[]{1, 2});
        var input = inputs.resolve(asset, version, metadata, CoverStyleSettings.defaults());
        assertNull(input.explicit()); assertArrayEquals(new byte[]{1, 2}, input.generated());
        assertNotEquals(generated.hash(), input.hash());
        assertSame(generated, inputs.resolve(asset, version, metadata, null).explicit());
    }

    @Test void halfOrInvalidSnapshotFailsClosedWithoutFallback() {
        var context = new HashMap<String, Object>();
        context.put(ConversionCoverInputs.LAYOUT, "TOP_CENTER");
        assertThrows(IllegalStateException.class, () -> inputs.fromSnapshot(context));
        context.put(ConversionCoverInputs.PALETTE, "UNKNOWN");
        assertThrows(IllegalStateException.class, () -> inputs.fromSnapshot(context));
        verifyNoInteractions(settings);
    }

    @Test void generatedInputHasContentHashAndDefensiveCopy() {
        byte[] bytes = {1, 2, 3};
        when(renderer.render("Book", null, version, CoverStyleSettings.defaults())).thenReturn(bytes);
        var input = inputs.resolve(asset, version, metadata, CoverStyleSettings.defaults());
        bytes[0] = 99;
        var copied = input.generated(); copied[1] = 99;
        assertArrayEquals(new byte[]{1, 2, 3}, input.generated());
        assertTrue(input.hash().matches("[a-f0-9]{64}"));
        assertFalse(input.toString().contains("Book"));
    }

    @Test void backgroundIdentityIsFrozenAndOldSnapshotDoesNotReadGlobalBackground() {
        UUID background=UUID.randomUUID();
        var value=new CoverStyleSettings(CoverStyleSettings.Layout.FRAME,CoverStyleSettings.Palette.FOREST,background);
        when(settings.configurationFor("TextCoverNode")).thenReturn(new CoverStyleSettingsService.Configuration(value,null));
        var selected=mock(OrganizerImageSelection.class);
        var frozen=CoverPluginFixture.renderer().freeze(value);when(selected.selected()).thenReturn(frozen);
        org.springframework.test.util.ReflectionTestUtils.setField(inputs,"imageSelection",selected);
        var snapshot=inputs.snapshot();
        assertEquals(background.toString(),snapshot.get(ConversionCoverInputs.BACKGROUND));
        var context=new HashMap<String,Object>();
        context.put(ConversionCoverInputs.LAYOUT,"FRAME");
        context.put(ConversionCoverInputs.PALETTE,"FOREST");
        context.put(ConversionCoverInputs.BACKGROUND,background.toString());
        assertThrows(IllegalStateException.class,()->inputs.fromSnapshot(context));
        context.put(ConversionCoverInputs.RECIPE,snapshot.get(ConversionCoverInputs.RECIPE));
        assertEquals(CoverPluginFixture.renderer().freeze(value),inputs.fromSnapshot(context));
        context.remove(ConversionCoverInputs.BACKGROUND);
        assertNull(inputs.fromSnapshot(context).backgroundId());
        context.put(ConversionCoverInputs.BACKGROUND,"not-a-resource");
        assertThrows(IllegalStateException.class,()->inputs.fromSnapshot(context));
    }
}
