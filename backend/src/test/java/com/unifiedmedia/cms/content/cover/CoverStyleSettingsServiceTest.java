package com.unifiedmedia.cms.content.cover;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.unifiedmedia.cms.entity.AppSetting;
import com.unifiedmedia.cms.repository.AppSettingRepository;
import com.unifiedmedia.cms.service.SettingsService;
import org.junit.jupiter.api.Test;
import java.util.Optional;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class CoverStyleSettingsServiceTest {
    @Test void independentLayersRoundTripWithoutDiscardingOtherFields() throws Exception {
        var value=new CoverStyleSettings(CoverStyleSettings.Layout.EDITORIAL,CoverStyleSettings.Palette.NAVY_COPPER,java.util.UUID.randomUUID(),null,CoverStyleSettings.Composition.DIAGONAL,CoverStyleSettings.Decoration.CORNERS,CoverStyleSettings.Typeface.MAIYUAN,CoverStyleSettings.Typeface.YOZAI);
        var parameters=BookCoverRenderer.legacyParameters(value);
        assertEquals(value,CoverStyleSettings.fromParameters(parameters));
        var row=new AppSetting();row.setSettingValue(new ObjectMapper().writeValueAsString(parameters));
        when(repository.findBySettingKey("plugin.node.TextCoverNode")).thenReturn(Optional.of(row));
        assertEquals(value,service.current());service.save(value);
        verify(settings).saveSetting("plugin.node.TextCoverNode",parameters);
        assertEquals(value,new ObjectMapper().readValue(new ObjectMapper().writeValueAsString(value),CoverStyleSettings.class));
        var recipe=new com.unifiedmedia.cms.pipeline.spi.GeneratedImageRecipe("text-cover","1.0.0","TextCoverNode",parameters);
        assertEquals(value,new CoverStyleSettings(value.layout(),value.palette(),value.backgroundId(),recipe).forEditing());
    }
    @Test void migratedNodeConfigurationWinsAndLegacyReferencesRetireOnlyOnExplicitSave(){
        var old=new AppSetting();old.setSettingValue("{\"layout\":\"FRAME\",\"palette\":\"SAND\"}");
        var current=new AppSetting();current.setSettingValue("{\"coverLayout\":\"TOP_CENTER\",\"coverPalette\":\"INK\"}");
        when(repository.findBySettingKey(CoverStyleSettingsService.KEY)).thenReturn(Optional.of(old));
        when(repository.findBySettingKey("plugin.node.TextCoverNode")).thenReturn(Optional.of(current));
        var value=service.current();assertEquals(CoverStyleSettings.Layout.TOP_CENTER,value.layout());
        verify(repository,never()).delete(any());verifyNoInteractions(settings);
        service.save(value);verify(repository).delete(old);
    }
    private final AppSettingRepository repository = mock(AppSettingRepository.class);
    private final SettingsService settings = mock(SettingsService.class);
    private final CoverBackgroundService backgrounds=mock(CoverBackgroundService.class);
    private final CoverStyleSettingsService service = new CoverStyleSettingsService(repository, settings, new ObjectMapper(), backgrounds);

    @Test void defaultOnlyWhenAbsentAndNeverWritesDuringRead() {
        when(repository.findBySettingKey(CoverStyleSettingsService.KEY)).thenReturn(Optional.empty());
        assertEquals(CoverStyleSettings.defaults(), service.current());
        verifyNoInteractions(settings);
    }

    @Test void persistedSettingsRoundTripAndFlush() throws Exception {
        var value = new CoverStyleSettings(CoverStyleSettings.Layout.FRAME, CoverStyleSettings.Palette.SAND);
        var row = new AppSetting();
        row.setSettingValue(new ObjectMapper().writeValueAsString(value));
        when(repository.findBySettingKey(CoverStyleSettingsService.KEY)).thenReturn(Optional.of(row));
        assertEquals(value, service.current());
        assertSame(value, service.save(value));
        verify(settings).saveSetting("plugin.node.TextCoverNode",BookCoverRenderer.legacyParameters(value));
        verify(repository).flush();
    }

    @Test void corruptedSettingsDoNotSilentlyFallBack() {
        for (String json : new String[]{"{}", "null", "{\"layout\":\"UNKNOWN\",\"palette\":\"INK\"}",
                "{\"layout\":\"CLASSIC\",\"palette\":\"INK\",\"secret\":\"private-value\"}"}) {
            var row = new AppSetting();
            row.setSettingValue(json);
            when(repository.findBySettingKey(CoverStyleSettingsService.KEY)).thenReturn(Optional.of(row));
            var error = assertThrows(IllegalStateException.class, service::current);
            assertFalse(error.getMessage().contains("private-value"));
        }
    }

    @Test void formatInheritsCurrentCommonWithoutPersistingACopy() {
        when(repository.findBySettingKey(anyString())).thenReturn(Optional.empty());
        var config = service.configuration();
        assertEquals(CoverStyleSettings.defaults(), config.common());
        assertNull(config.epubOverride());
        verifyNoInteractions(settings);
    }

    @Test void epubOverrideIsIndependentOfCommon() throws Exception {
        var common = CoverStyleSettings.defaults();
        var epub = new CoverStyleSettings(CoverStyleSettings.Layout.TOP_CENTER, CoverStyleSettings.Palette.SAND);
        var commonRow = new AppSetting(); commonRow.setSettingValue(new ObjectMapper().writeValueAsString(common));
        var epubRow = new AppSetting(); epubRow.setSettingValue(new ObjectMapper().writeValueAsString(epub));
        when(repository.findBySettingKey(CoverStyleSettingsService.KEY)).thenReturn(Optional.of(commonRow));
        when(repository.findBySettingKey(CoverStyleSettingsService.EPUB_KEY)).thenReturn(Optional.of(epubRow));
        assertEquals(new CoverStyleSettingsService.Configuration(common, epub), service.configuration());
        assertEquals(common, service.effectiveEpub());
        service.saveConfiguration(new CoverStyleSettingsService.Configuration(common, epub));
        verify(settings).saveSetting("plugin.node.TextCoverNode",BookCoverRenderer.legacyParameters(common));
        verify(settings,never()).saveSetting(CoverStyleSettingsService.epubKey("TextCoverNode"), epub);
        verify(repository,never()).delete(epubRow);
    }

    @Test void savingCommonRetainsRetiredFormatOverride() {
        var row = new AppSetting();
        when(repository.findBySettingKey(CoverStyleSettingsService.EPUB_KEY)).thenReturn(Optional.of(row));
        service.saveConfiguration(new CoverStyleSettingsService.Configuration(CoverStyleSettings.defaults(), null));
        verify(repository,never()).delete(row);
        verify(settings, never()).saveSetting(eq(CoverStyleSettingsService.EPUB_KEY), any());
        verify(repository).flush();
        assertThrows(IllegalArgumentException.class, () -> new CoverStyleSettingsService.Configuration(null, null));
    }
}
