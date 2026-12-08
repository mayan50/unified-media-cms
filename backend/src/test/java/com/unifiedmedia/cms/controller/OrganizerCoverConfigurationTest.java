package com.unifiedmedia.cms.controller;

import com.unifiedmedia.cms.content.cover.*;
import org.junit.jupiter.api.Test;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

class OrganizerCoverConfigurationTest {
    @Test void schemaUsesExistingCoverSettingsWithoutWritingDefaults() throws Exception {
        var covers=mock(CoverStyleSettingsService.class);
        var background=java.util.UUID.randomUUID();
        when(covers.current()).thenReturn(new CoverStyleSettings(CoverStyleSettings.Layout.TOP_CENTER,CoverStyleSettings.Palette.SAND,background));
        var controller=new ProductController(null,null,null,covers);
        org.springframework.test.web.servlet.setup.MockMvcBuilders.standaloneSetup(controller).build()
                .perform(get("/api/products/novel-organizer/cover-configuration"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.values.layout").value("TOP_CENTER"))
                .andExpect(jsonPath("$.values.palette").value("SAND"))
                .andExpect(jsonPath("$.values.backgroundId").value(background.toString()))
                .andExpect(jsonPath("$.fields[2].type").value("background"))
                .andExpect(jsonPath("$.fields[0].options[3]").value("TOP_CENTER"));
        verify(covers).current();verifyNoMoreInteractions(covers);
    }
}
