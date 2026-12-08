package com.unifiedmedia.cms.plugin;

import com.unifiedmedia.cms.dto.PluginInfoDTO;
import com.unifiedmedia.cms.dto.PluginReloadResponse;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.pf4j.PluginState;
import org.springframework.stereotype.Service;
import java.util.List;

@Slf4j
@Service
@RequiredArgsConstructor
public class PluginService {
    private final PluginReloadCoordinator reloadCoordinator;
    private final Pf4jPluginManager plugins;

    public List<PluginInfoDTO> listPlugins() {
        return plugins.captureBookPluginCatalog().stream().map(entry -> {
            var descriptor=entry.descriptor();
            var dto=new PluginInfoDTO();
            dto.setPluginId(descriptor.getPluginId());
            dto.setCapabilities(entry.capabilities());
            dto.setWebSearch(entry.capabilities().stream().anyMatch(capability->"webSearch".equals(capability.category())));
            dto.setRunning(descriptor.getState()==PluginState.STARTED);
            dto.setState(descriptor.getState().name());
            dto.setName(descriptor.getName());
            dto.setDescription(descriptor.getDescription());
            dto.setVersion(descriptor.getVersion());
            dto.setProvider(descriptor.getProvider());
            return dto;
        }).toList();
    }

    public PluginReloadResponse reload() {
        int count=reloadCoordinator.reloadAllPlugins();
        var result=new PluginReloadResponse();
        result.setStatus("OK");
        result.setPluginCount(count);
        result.setCapabilityCount(plugins.captureBookPluginCatalog().stream().mapToInt(entry->entry.capabilities().size()).sum());
        log.info("[Plugins] Reloaded {} packages with {} business capabilities",count,result.getCapabilityCount());
        return result;
    }
}
