package com.unifiedmedia.cms.plugin;

import com.unifiedmedia.cms.content.cover.*;
import org.junit.jupiter.api.Test;
import java.util.UUID;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class CoverStyleControllerTest {
    @Test void thumbnailUsesActualRendererPixelsAndNeverSaves() throws Exception {
        var settings=mock(CoverStyleSettingsService.class);
        var generators=CoverPluginFixture.renderer();
        var renderer=new ManagedCoverRendering(generators,mock(CoverBackgroundService.class));
        var controller=new CoverStyleController(settings,renderer,generators,mock(NodeDefaultSettingsService.class));
        var options=new CoverStyleSettings(CoverStyleSettings.Layout.TITLE_LEFT,CoverStyleSettings.Palette.CORAL,null,null,CoverStyleSettings.Composition.QUIET_CIRCLES,CoverStyleSettings.Decoration.ROUNDED,CoverStyleSettings.Typeface.SERIF,null);
        var request=new CoverStyleController.Preview("山海之间","林间",UUID.randomUUID(),options);
        var full=javax.imageio.ImageIO.read(new java.io.ByteArrayInputStream(controller.preview("text-cover",request).getBody()));
        var small=javax.imageio.ImageIO.read(new java.io.ByteArrayInputStream(controller.thumbnail("text-cover",request).getBody()));
        assertEquals(150,small.getWidth());assertEquals(210,small.getHeight());
        var expected=new java.awt.image.BufferedImage(150,210,java.awt.image.BufferedImage.TYPE_INT_RGB);
        var graphics=expected.createGraphics();
        graphics.setRenderingHint(java.awt.RenderingHints.KEY_INTERPOLATION,java.awt.RenderingHints.VALUE_INTERPOLATION_BICUBIC);
        graphics.drawImage(full,0,0,150,210,null);graphics.dispose();
        for(int y=0;y<210;y++)for(int x=0;x<150;x++)assertEquals(expected.getRGB(x,y),small.getRGB(x,y));
        verifyNoInteractions(settings);
    }
    @Test void previewUsesEffectiveOptionsWithoutSaving() {
        var settings = mock(CoverStyleSettingsService.class);
        var renderer = mock(ManagedCoverRendering.class);
        var generators=CoverPluginFixture.renderer();
        var defaults=mock(NodeDefaultSettingsService.class);
        var controller = new CoverStyleController(settings, renderer,generators,defaults);
        var global = CoverStyleSettings.defaults();
        var id = UUID.randomUUID();
        when(settings.currentFor("TextCoverNode")).thenReturn(global);
        when(defaults.view("text-cover","TextCoverNode")).thenReturn(new NodeDefaultSettingsService.View(java.util.List.of(),BookCoverRenderer.legacyParameters(global),java.util.Set.of(),new NodeDefaultSettingsService.CookieState(false,false,false)));
        var frozen=generators.freeze(global);
        when(renderer.render("Title", "Author", id, frozen)).thenReturn(new byte[]{1, 2, 3});
        var response = controller.preview("text-cover",new CoverStyleController.Preview("Title", "Author", id, null));
        assertArrayEquals(new byte[]{1, 2, 3}, response.getBody());
        assertEquals("no-store", response.getHeaders().getCacheControl());
        verify(settings, never()).save(any());
        verify(renderer).render("Title", "Author", id, frozen);
    }

    @Test void previewRequestStringDoesNotExposeContent() {
        var request = new CoverStyleController.Preview("private-title", "private-author", UUID.randomUUID(), CoverStyleSettings.defaults());
        assertFalse(request.toString().contains("private-title"));
        assertFalse(request.toString().contains("private-author"));
    }
}
