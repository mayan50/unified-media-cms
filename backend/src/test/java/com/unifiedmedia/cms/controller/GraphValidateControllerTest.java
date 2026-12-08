package com.unifiedmedia.cms.controller;

import org.junit.jupiter.api.Test;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

/** Obsolete graph input cannot reach the compiler or managed-secret services. */
class GraphValidateControllerTest {
    @Test void validInvalidAndEmptyGraphInputsAreAllRetired() throws Exception {
        var http=MockMvcBuilders.standaloneSetup(new GraphValidateController()).build();
        for(String body:java.util.List.of("","{","{\"schemaVersion\":2,\"nodes\":[],\"edges\":[]}")) {
            http.perform(post("/api/pipeline/graphs/validate").contentType(MediaType.APPLICATION_JSON).content(body))
                    .andExpect(status().isGone());
        }
    }
    @Test void existingTemplateDoesNotReactivateEditorValidation() throws Exception {
        var http=MockMvcBuilders.standaloneSetup(new GraphValidateController()).build();
        http.perform(post("/api/pipeline/graphs/validate").param("existingTemplateId",java.util.UUID.randomUUID().toString())
                .contentType(MediaType.APPLICATION_JSON).content("{}")).andExpect(status().isGone());
    }
}
