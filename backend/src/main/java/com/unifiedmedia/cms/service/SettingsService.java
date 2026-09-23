package com.unifiedmedia.cms.service;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.unifiedmedia.cms.entity.AppSetting;
import com.unifiedmedia.cms.repository.AppSettingRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.Map;
import java.util.Optional;

@Slf4j
@Service
@RequiredArgsConstructor
public class SettingsService {

    private final AppSettingRepository appSettingRepository;
    private final ObjectMapper objectMapper;

    @Transactional(readOnly = true)
    public Optional<AppSetting> getSetting(String key) {
        return appSettingRepository.findBySettingKey(key);
    }

    @Transactional(readOnly = true)
    public Map<String, Object> getLlmConfig() {
        return appSettingRepository.findBySettingKey("llm_config")
                .map(s -> {
                    try { return objectMapper.readValue(s.getSettingValue(), new TypeReference<Map<String, Object>>() {}); }
                    catch (Exception e) { log.warn("Failed to parse llm_config setting: {}", e.getMessage()); return Map.<String, Object>of(); }
                })
                .orElse(Map.of());
    }

    @Transactional
    public AppSetting saveSetting(String key, Object value) {
        AppSetting setting = appSettingRepository.findBySettingKey(key)
                .orElse(AppSetting.builder().settingKey(key).build());
        try {
            // 如果 value 是 String，确保它是有效的 JSON：
            // 纯字符串如 "test-value" 在 JSON 列中不合法，需要序列化为 "\"test-value\""
            if (value instanceof String s) {
                setting.setSettingValue(objectMapper.writeValueAsString(s));
            } else {
                setting.setSettingValue(objectMapper.writeValueAsString(value));
            }
        } catch (Exception e) {
            setting.setSettingValue("{}");
        }
        return appSettingRepository.save(setting);
    }

    @Transactional
    public AppSetting saveLlmConfig(String provider, String baseUrl, String apiKey, String modelName) {
        Map<String, Object> config = Map.of(
                "provider", provider != null ? provider : "ollama",
                "baseUrl", baseUrl != null ? baseUrl : "",
                "apiKey", apiKey != null ? apiKey : "",
                "modelName", modelName != null ? modelName : ""
        );
        return saveSetting("llm_config", config);
    }
}
