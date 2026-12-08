package com.unifiedmedia.cms.controller;

import com.unifiedmedia.cms.entity.AppSetting;
import com.unifiedmedia.cms.service.SettingsService;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.http.HttpStatus;

@RestController
@RequestMapping("/api/settings")
@RequiredArgsConstructor
public class SettingsController {
    private final SettingsService settingsService;
    @GetMapping("/{key}") public ResponseEntity<AppSetting> getSetting(@PathVariable String key){
        rejectProtectedSettingKey(key);
        return settingsService.getSetting(key).map(ResponseEntity::ok).orElse(ResponseEntity.notFound().build());
    }
    @PostMapping("/{key}") public ResponseEntity<AppSetting> saveSetting(@PathVariable String key,@RequestBody Object value){
        rejectProtectedSettingKey(key);return ResponseEntity.ok(settingsService.saveSetting(key,value));
    }
    private static void rejectProtectedSettingKey(String key){
        if("llm".equals(key)||"llm_config".equals(key))throw new ResponseStatusException(HttpStatus.GONE,"旧AI配置已移除，请使用模型服务设置");
        if(key!=null&&(key.startsWith("plugin.node.")||key.startsWith("plugin.web-search.")))throw new ResponseStatusException(HttpStatus.BAD_REQUEST,"插件配置必须使用专用设置接口");
    }
}
