package com.unifiedmedia.cms.controller;

import com.unifiedmedia.cms.service.TemplateService;
import com.unifiedmedia.cms.service.PipelineJobService;
import org.junit.jupiter.api.Test;
import org.springframework.web.server.ResponseStatusException;
import java.util.Map;
import java.util.UUID;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

class RetiredAuthoringControllerTest {
    @Test void retiredWritesAreRejectedThroughHttpWithoutCallingServices() throws Exception {
        var templates = mock(TemplateService.class);
        var jobs = mock(PipelineJobService.class);
        var http = org.springframework.test.web.servlet.setup.MockMvcBuilders.standaloneSetup(
                new TemplateController(templates), new PipelineJobController(jobs, null, null, null, null)).build();
        var id = UUID.randomUUID();
        for (var request : java.util.List.of(
                org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post("/api/templates"),
                org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put("/api/templates/" + id),
                org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post("/api/templates/" + id + "/duplicate"),
                org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post("/api/pipeline/jobs"))) {
            http.perform(request.contentType(org.springframework.http.MediaType.APPLICATION_JSON)
                    .content("{\"name\":\"retired-authoring\"}"))
                    .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.status().isGone());
        }
        http.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put("/api/pipeline/jobs/" + id)
                        .contentType(org.springframework.http.MediaType.APPLICATION_JSON)
                        .content("{\"name\":\"must-not-rename\",\"jobConfigs\":{}}"))
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.status().isGone());
        verifyNoInteractions(templates, jobs);
    }

    @Test void templateAuthoringNeverReachesPersistence() {
        var service=mock(TemplateService.class);
        var controller=new TemplateController(service);
        assertGone(()->controller.createTemplate(null));
        assertGone(()->controller.updateTemplate(UUID.randomUUID(),null));
        assertGone(()->controller.duplicateTemplate(UUID.randomUUID()));
        verifyNoInteractions(service);
    }
    @Test void advancedJobCreationAndConfigurationCannotBypassRetirement() {
        var service=mock(PipelineJobService.class);
        var controller=new PipelineJobController(service,null,null,null,null);
        assertGone(()->controller.createJob(null));
        for(String field:java.util.List.of("jobConfigs","inputPathText","triggerMode","graphDefinition")) {
            assertGone(()->controller.updateJob(UUID.randomUUID(),Map.of("name","unchanged",field,"blocked")));
        }
        verifyNoInteractions(service);
    }
    @Test void historicalTemplateReadRemainsAvailable() {
        var service=mock(TemplateService.class);
        new TemplateController(service).listTemplates();
        verify(service).listTemplates();
        verifyNoMoreInteractions(service);
    }
    @Test void recordRenameRemainsAvailable() {
        var service=mock(PipelineJobService.class);
        var id=UUID.randomUUID();
        when(service.getJob(id)).thenReturn(java.util.Optional.empty());
        var controller=new PipelineJobController(service,null,null,null,null);
        controller.updateJob(id,Map.of("name","新的记录名称"));
        verify(service).updateJob(id,Map.of("name","新的记录名称"));
        verify(service).getJob(id);
        verifyNoMoreInteractions(service);
    }
    private static void assertGone(org.assertj.core.api.ThrowableAssert.ThrowingCallable action) {
        assertThatThrownBy(action).isInstanceOfSatisfying(ResponseStatusException.class,
                ex->assertThat(ex.getStatusCode().value()).isEqualTo(410));
    }
}
