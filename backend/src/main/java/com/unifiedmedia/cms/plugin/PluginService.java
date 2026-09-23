package com.unifiedmedia.cms.plugin;

import com.unifiedmedia.cms.dto.PluginInfoDTO;
import com.unifiedmedia.cms.dto.PluginReloadResponse;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.util.List;
import java.util.Map;

@Slf4j
@Service
@RequiredArgsConstructor
public class PluginService {

    private final Pf4jPluginManager pluginManager;
    private final NodeRegistry nodeRegistry;

    public List<PluginInfoDTO> listPlugins() {
        Map<String, List<String>> pluginNodeMap = nodeRegistry.getPluginNodeMap();
        Map<String, Map<String, String>> metaMap = nodeRegistry.getPluginMetas();

        return pluginNodeMap.entrySet().stream().map(entry -> {
            String pluginId = entry.getKey();
            List<String> nodeNames = entry.getValue();

            PluginInfoDTO dto = new PluginInfoDTO();
            dto.setPluginId(pluginId);
            dto.setNodeCount(nodeNames.size());
            dto.setNodeNames(nodeNames);
            dto.setRunning(true);

            Map<String, String> meta = metaMap.get(pluginId);
            if (meta != null) {
                dto.setName(meta.getOrDefault("name", ""));
                dto.setDescription(meta.getOrDefault("description", ""));
                String version = meta.get("version");
                if (version != null && !version.isBlank()) {
                    dto.setVersion(version);
                }
            }
            return dto;
        }).toList();
    }

    public PluginReloadResponse reload() {
        int count = pluginManager.reloadAllPlugins();
        PluginReloadResponse resp = new PluginReloadResponse();
        resp.setStatus("OK");
        resp.setNodesAdded(count);
        log.info("[PluginService] Reload complete. {} nodes added.", count);
        return resp;
    }
}