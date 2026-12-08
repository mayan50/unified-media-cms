package com.unifiedmedia.cms.controller;

import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** Retired authoring endpoint. No parsing, graph compilation or secret lookup. */
@RestController
@RequestMapping("/api/pipeline/graphs")
public class GraphValidateController {
    @PostMapping("/validate")
    public void validate() {
        throw TemplateController.retired();
    }
}
