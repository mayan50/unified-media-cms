package com.unifiedmedia.cms.plugin;

import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.*;
import java.util.Map;
import com.unifiedmedia.cms.security.resolve.SecretFieldUpdate;

@RestController @RequiredArgsConstructor
@RequestMapping("/api/plugins/{plugin}/nodes/{type}/configuration")
public class NodeDefaultSettingsController {
    private final NodeDefaultSettingsService settings;
    @GetMapping public NodeDefaultSettingsService.View get(@PathVariable String plugin,@PathVariable String type) { return settings.view(plugin,type); }
    public record ConfigurationUpdate(Map<String,Object> values,SecretFieldUpdate cookieUpdate,Map<String,SecretFieldUpdate> secretUpdates) {
        public ConfigurationUpdate(Map<String,Object> values,SecretFieldUpdate cookieUpdate){this(values,cookieUpdate,null);}
        @Override public String toString() { return "ConfigurationUpdate[values=***, cookieUpdate=***]"; }
    }
    @PutMapping public NodeDefaultSettingsService.View save(@PathVariable String plugin,@PathVariable String type,@RequestBody ConfigurationUpdate update) {
        return settings.saveConfiguration(plugin,type,update.values(),update.cookieUpdate(),update.secretUpdates());
    }
}
