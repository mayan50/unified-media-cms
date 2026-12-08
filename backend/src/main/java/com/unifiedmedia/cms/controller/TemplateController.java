package com.unifiedmedia.cms.controller;

import com.unifiedmedia.cms.dto.TemplateRequest;
import com.unifiedmedia.cms.dto.TemplateResponse;
import com.unifiedmedia.cms.service.TemplateService;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.util.List;
import java.util.UUID;

@RestController
@RequestMapping("/api/templates")
@RequiredArgsConstructor
public class TemplateController {

    private final TemplateService templateService;

    @GetMapping
    public ResponseEntity<List<TemplateResponse>> listTemplates() {
        return ResponseEntity.ok(templateService.listTemplates());
    }

    @GetMapping("/{id}")
    public ResponseEntity<TemplateResponse> getTemplate(@PathVariable UUID id) {
        return templateService.getTemplate(id)
                .map(ResponseEntity::ok)
                .orElse(ResponseEntity.notFound().build());
    }

    @PostMapping
    public ResponseEntity<TemplateResponse> createTemplate(@Valid @RequestBody TemplateRequest request) {
        throw retired();
    }

    @PutMapping("/{id}")
    public ResponseEntity<TemplateResponse> updateTemplate(@PathVariable UUID id, @Valid @RequestBody TemplateRequest request) {
        throw retired();
    }

    @DeleteMapping("/{id}")
    public ResponseEntity<Void> deleteTemplate(@PathVariable UUID id) {
        templateService.deleteTemplate(id);
        return ResponseEntity.noContent().build();
    }

    @PostMapping("/{id}/duplicate")
    public ResponseEntity<TemplateResponse> duplicateTemplate(@PathVariable UUID id) {
        throw retired();
    }

    static org.springframework.web.server.ResponseStatusException retired() {
        return new org.springframework.web.server.ResponseStatusException(
                org.springframework.http.HttpStatus.GONE,
                "自定义流程编排已退役，请使用文件整理或自动整理；既有历史记录仍保留");
    }
}
