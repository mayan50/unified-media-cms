package com.unifiedmedia.cms.controller;

import com.unifiedmedia.cms.dto.LlmConfigRequest;
import com.unifiedmedia.cms.entity.AppSetting;
import com.unifiedmedia.cms.service.SettingsService;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.*;

@Slf4j
@RestController
@RequestMapping("/api/settings")
@RequiredArgsConstructor
public class SettingsController {

    private final SettingsService settingsService;

    @GetMapping("/llm")
    public ResponseEntity<Map<String, Object>> getLlmConfig() {
        return ResponseEntity.ok(settingsService.getLlmConfig());
    }

    @PostMapping("/llm")
    public ResponseEntity<AppSetting> saveLlmConfig(@Valid @RequestBody LlmConfigRequest request) {
        return ResponseEntity.ok(settingsService.saveLlmConfig(
                request.getProvider(), request.getBaseUrl(),
                request.getApiKey(), request.getModelName()
        ));
    }

    /**
     * 代理获取 Ollama 模型列表。
     * 前端无法直接调用 Ollama API（跨域），因此由后端代理。
     */
    @GetMapping("/ollama/models")
    public ResponseEntity<List<Map<String, Object>>> listOllamaModels(@RequestParam String baseUrl) {
        try {
            String url = baseUrl.endsWith("/") ? baseUrl + "api/tags" : baseUrl + "/api/tags";
            HttpClient client = HttpClient.newBuilder()
                    .connectTimeout(Duration.ofSeconds(5))
                    .build();
            HttpRequest request = HttpRequest.newBuilder()
                    .uri(URI.create(url))
                    .timeout(Duration.ofSeconds(10))
                    .GET()
                    .build();
            HttpResponse<String> response = client.send(request, HttpResponse.BodyHandlers.ofString());

            if (response.statusCode() == 200) {
                com.fasterxml.jackson.databind.ObjectMapper mapper = new com.fasterxml.jackson.databind.ObjectMapper();
                Map<String, Object> body = mapper.readValue(response.body(), new com.fasterxml.jackson.core.type.TypeReference<>() {});
                @SuppressWarnings("unchecked")
                List<Map<String, Object>> models = (List<Map<String, Object>>) body.getOrDefault("models", List.of());
                // 只返回 name 和 size，精简数据
                List<Map<String, Object>> result = new ArrayList<>();
                for (Map<String, Object> m : models) {
                    Map<String, Object> item = new LinkedHashMap<>();
                    item.put("name", m.get("name"));
                    item.put("size", m.get("size"));
                    result.add(item);
                }
                return ResponseEntity.ok(result);
            } else {
                log.warn("Ollama API returned status {}: {}", response.statusCode(), response.body());
                return ResponseEntity.status(response.statusCode()).build();
            }
        } catch (Exception e) {
            log.error("Failed to fetch Ollama models from {}: {}", baseUrl, e.getMessage());
            return ResponseEntity.status(502).build();
        }
    }

    @GetMapping("/{key}")
    public ResponseEntity<AppSetting> getSetting(@PathVariable String key) {
        return settingsService.getSetting(key)
                .map(ResponseEntity::ok)
                .orElse(ResponseEntity.notFound().build());
    }

    @PostMapping("/{key}")
    public ResponseEntity<AppSetting> saveSetting(
            @PathVariable String key,
            @RequestBody Object value) {
        return ResponseEntity.ok(settingsService.saveSetting(key, value));
    }
}
