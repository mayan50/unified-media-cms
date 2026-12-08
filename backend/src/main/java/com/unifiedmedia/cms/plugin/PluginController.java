package com.unifiedmedia.cms.plugin;

import com.unifiedmedia.cms.dto.PluginInfoDTO;
import com.unifiedmedia.cms.dto.PluginReloadResponse;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/**
 * 插件管理 API 唯一入口。
 * Controller 只负责 HTTP 投影；运行状态、节点列表和 reload 语义统一由 PluginService 提供。
 */
@RestController
@RequestMapping("/api/plugins")
@RequiredArgsConstructor
public class PluginController {

    private final PluginService pluginService;

    @GetMapping
    public ResponseEntity<List<PluginInfoDTO>> listPlugins() {
        return ResponseEntity.ok(pluginService.listPlugins());
    }

    @PostMapping("/reload")
    public ResponseEntity<PluginReloadResponse> reload() {
        return ResponseEntity.ok(pluginService.reload());
    }
}
