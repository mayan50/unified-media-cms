package com.unifiedmedia.cms.controller;

import com.unifiedmedia.cms.content.ResourceLocationSettingsService;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import java.util.Map;

@RestController @RequiredArgsConstructor
@RequestMapping("/api/settings/resource-location")
public class ResourceLocationSettingsController {
    private final ResourceLocationSettingsService settings;
    @GetMapping public ResponseEntity<?> get() {
        try { return ResponseEntity.ok(settings.get()); }
        catch (RuntimeException failure) { return ResponseEntity.status(409).body(Map.of("message","资源位置读取失败，请检查存储配置")); }
    }
    @PutMapping public ResponseEntity<?> save(@RequestBody ResourceLocationSettingsService.Update update) {
        try { return ResponseEntity.ok(settings.save(update)); }
        catch (IllegalArgumentException invalid) { return ResponseEntity.badRequest().body(Map.of("message",invalid.getMessage())); }
        catch (RuntimeException failure) { return ResponseEntity.status(409).body(Map.of("message","资源位置保存失败，已有文件未移动，请刷新后重试")); }
    }
}
