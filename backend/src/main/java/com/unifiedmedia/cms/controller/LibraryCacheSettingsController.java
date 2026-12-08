package com.unifiedmedia.cms.controller;

import com.unifiedmedia.cms.library.store.LibraryMetadataCacheMaintenance;
import com.unifiedmedia.cms.library.store.LibraryMetadataCachePolicy;
import com.unifiedmedia.cms.library.store.LibraryMetadataCacheSettingsService;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 资源库可重建副本的系统缓存设置（REQ-LIBRARY-01 2026-11-19）。
 * 位置、容量、过期与自动回收在这里统一配置；资源库界面不再提供缓存设置。
 */
@RestController
@RequestMapping("/api/settings/cache/libraries")
public class LibraryCacheSettingsController {

    private final LibraryMetadataCacheSettingsService settings;
    private final LibraryMetadataCacheMaintenance maintenance;

    public LibraryCacheSettingsController(LibraryMetadataCacheSettingsService settings,
                                          LibraryMetadataCacheMaintenance maintenance) {
        this.settings = settings;
        this.maintenance = maintenance;
    }

    @GetMapping
    public LibraryMetadataCachePolicy get() { return settings.get(); }

    public record SettingsRequest(Boolean enabled, Long maxBytes, Integer retentionDays,
                                  Boolean autoCleanupEnabled) {
        public SettingsRequest {
            if (enabled == null || maxBytes == null || retentionDays == null || autoCleanupEnabled == null) {
                throw new IllegalArgumentException("资源库资料缓存设置需要完整参数");
            }
        }
        LibraryMetadataCachePolicy policy() {
            return new LibraryMetadataCachePolicy(enabled, maxBytes, retentionDays, autoCleanupEnabled);
        }
    }

    /** 保存后立即按新策略回收一次，结果与设置一起返回，便于确认实际生效范围。 */
    @PutMapping
    public Map<String, Object> save(@RequestBody SettingsRequest request) {
        LibraryMetadataCachePolicy policy = settings.save(request.policy());
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("policy", policy);
        body.put("sweep", maintenance.sweep());
        return body;
    }
}
