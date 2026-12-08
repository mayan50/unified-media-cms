package com.unifiedmedia.cms.product;

import com.unifiedmedia.cms.organizer.spi.*;
import com.unifiedmedia.cms.plugin.NodeDefaultSettingsService;
import com.unifiedmedia.cms.plugin.Pf4jPluginManager;
import com.unifiedmedia.cms.ai.AiCapabilityService;
import org.springframework.stereotype.Service;
import java.util.*;

/** Captures selected supplements and their capabilities without graph construction. */
@Service
public final class BookSupplementConfiguration {
    private final Pf4jPluginManager plugins;
    private final NodeDefaultSettingsService defaults;
    public BookSupplementConfiguration(Pf4jPluginManager plugins,NodeDefaultSettingsService defaults) {
        this.plugins=plugins;this.defaults=defaults;
    }
    public record Plan(String extensionId, NodeDefaultSettingsService.FrozenBookSettings settings,
                       Set<BookExtension.Requirement> requirements,String displayName) {
        public Plan(String extensionId,NodeDefaultSettingsService.FrozenBookSettings settings,Set<BookExtension.Requirement> requirements) {
            this(extensionId,settings,requirements,extensionId);
        }
        public Plan {
            Objects.requireNonNull(extensionId);Objects.requireNonNull(settings);
            requirements=Set.copyOf(requirements);
            displayName=displayName==null||displayName.isBlank()?extensionId:displayName;
            if(!settings.credentials().isEmpty())throw new IllegalArgumentException("资料补充使用公共能力，不接受独立凭据");
        }
        @Override public String toString() { return "FrozenBookSupplement"; }
        public String executionPurpose() {
            return "supplement."+UUID.nameUUIDFromBytes(extensionId.getBytes(java.nio.charset.StandardCharsets.UTF_8));
        }
    }
    public Plan freeze(String extensionId,Map<String,Object> overrides) {
        var capability=plugins.captureBookExtensions().get(extensionId);
        if(capability==null||!(capability.plugin() instanceof BookSupplementPlugin supplement))
            throw new IllegalArgumentException("选定的资料补充插件不可用");
        var frozen=defaults.freezeBook(supplement.settings().id(),overrides);
        if(!capability.pluginId().equals(frozen.pluginId())||!capability.version().equals(frozen.version()))
            throw new IllegalStateException("资料补充插件在配置期间发生变化");
        supplement.validateConfiguration(frozen.values());
        for(var field:supplement.settings().schema().fields())
            if("ai_model".equals(field.type()))
                com.unifiedmedia.cms.pipeline.spi.AiCapability.ModelRef.parse(Objects.toString(frozen.values().get(field.key()),""));
        return new Plan(extensionId,frozen,supplement.declaration().requirements(),supplement.declaration().name());
    }
    public List<AiCapabilityService.ModelUse> modelUses(Plan plan) {
        var capability=require(plan);
        if(!plan.requirements().contains(BookExtension.Requirement.AI))return List.of();
        return capability.plugin().settings().schema().fields().stream().filter(field->"ai_model".equals(field.type()))
                .map(field->new AiCapabilityService.ModelUse(plan.settings().pluginId(),
                        Objects.toString(plan.settings().values().get(field.key()),""),false)).toList();
    }
    public List<String> searchConsumers(Plan plan) {
        require(plan);
        return plan.requirements().contains(BookExtension.Requirement.WEB_SEARCH)?List.of(plan.settings().pluginId()):List.of();
    }
    public Pf4jPluginManager.ExtensionCapability require(Plan plan) {
        var capability=plugins.captureBookExtensions().get(plan.extensionId());
        if(capability==null||!(capability.plugin() instanceof BookSupplementPlugin)
                ||!plan.settings().pluginId().equals(capability.pluginId())||!plan.settings().version().equals(capability.version())
                ||!plan.settings().configurationId().equals(capability.plugin().settings().id())
                ||!plan.requirements().equals(capability.plugin().declaration().requirements()))
            throw new IllegalStateException("本次资料补充插件或配置声明已变化，请恢复原版本后继续");
        return capability;
    }
}
