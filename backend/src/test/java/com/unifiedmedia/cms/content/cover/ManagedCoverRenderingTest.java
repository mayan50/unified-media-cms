package com.unifiedmedia.cms.content.cover;

import org.junit.jupiter.api.Test;
import java.util.UUID;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class ManagedCoverRenderingTest {
    final BookCoverRenderer bitmap=mock(BookCoverRenderer.class);
    final CoverBackgroundService backgrounds=mock(CoverBackgroundService.class);
    final ManagedCoverRendering rendering=new ManagedCoverRendering(bitmap,backgrounds);
    final UUID version=UUID.randomUUID();
    @Test void noBackgroundPreservesOldOfflinePath() {
        var options=CoverStyleSettings.defaults();
        when(bitmap.render("Book","Author",version,options)).thenReturn(new byte[]{1});
        assertArrayEquals(new byte[]{1},rendering.render("Book","Author",version,options));
        verifyNoInteractions(backgrounds);
    }
    @Test void chosenResourceMustLoadBeforeRenderingAndFailuresNeverFallBack() {
        UUID id=UUID.randomUUID();
        var options=new CoverStyleSettings(CoverStyleSettings.Layout.FRAME,CoverStyleSettings.Palette.INK,id);
        var prepared=new CoverBackgroundCodec.Prepared(new byte[]{1},"a".repeat(64),80,50);
        when(backgrounds.read(id)).thenReturn(prepared);
        when(bitmap.render("Book","Author",version,options,prepared)).thenReturn(new byte[]{2});
        assertArrayEquals(new byte[]{2},rendering.render("Book","Author",version,options));
        verify(bitmap,never()).render(any(),any(),any(),any());
        when(backgrounds.read(id)).thenThrow(new IllegalArgumentException("封面背景资源不存在"));
        assertThrows(IllegalArgumentException.class,()->rendering.render("Book","Author",version,options));
        verify(bitmap,times(1)).render("Book","Author",version,options,prepared);
    }
    @Test void randomResolutionRetainsBackgroundAndLegacyJsonHasNone() throws Exception {
        var id=UUID.randomUUID();
        var settings=new CoverStyleSettings(CoverStyleSettings.Layout.RANDOM,CoverStyleSettings.Palette.RANDOM,id);
        var actual=CoverPluginFixture.renderer().effectiveOptions(version,settings);
        assertEquals(id,actual.backgroundId());
        assertNotEquals(CoverStyleSettings.Layout.RANDOM,actual.layout());
        assertNull(new com.fasterxml.jackson.databind.ObjectMapper().readValue("{\"layout\":\"FRAME\",\"palette\":\"INK\"}",CoverStyleSettings.class).backgroundId());
        assertThrows(IllegalStateException.class,()->CoverPluginFixture.renderer().render("Book","Author",version,settings));
    }
}
