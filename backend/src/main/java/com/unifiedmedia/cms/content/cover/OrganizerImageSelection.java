package com.unifiedmedia.cms.content.cover;

import com.unifiedmedia.cms.product.OrganizerSourceRegistry;
import com.unifiedmedia.cms.plugin.NodeDefaultSettingsService;
import com.unifiedmedia.cms.pipeline.spi.GeneratedImageRecipe;
import com.unifiedmedia.cms.service.SettingsService;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.core.type.TypeReference;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import java.util.*;

/** Same saved switches/order as ordinary organizing, without coupling conversion to ProductService. */
@Service @RequiredArgsConstructor
public class OrganizerImageSelection {
    private final OrganizerSourceRegistry extensions;
    private final SettingsService settings;
    private final NodeDefaultSettingsService defaults;
    private final BookCoverRenderer generators;
    private final ObjectMapper mapper;
    public CoverStyleSettings selected(){
        try{
            Map<String,Object> enabled=settings.getSetting("organizer_capabilities").isPresent()
                ?mapper.readValue(settings.getSetting("organizer_capabilities").orElseThrow().getSettingValue(),new TypeReference<>(){}):Map.of();
            List<String> order=settings.getSetting("organizer_extension_order").isPresent()
                ?mapper.readValue(settings.getSetting("organizer_extension_order").orElseThrow().getSettingValue(),new TypeReference<>(){}):List.of();
            Map<String,String> known=settings.getSetting("organizer_image_catalog").isPresent()
                ?mapper.readValue(settings.getSetting("organizer_image_catalog").orElseThrow().getSettingValue(),new TypeReference<>(){}):Map.of();
            var installed=extensions.extensions();
            if(known.keySet().stream().anyMatch(id->Boolean.TRUE.equals(enabled.get(id))&&installed.stream().noneMatch(extension->extension.id().equals(id))))
                throw new IllegalStateException("已选用的图片补充插件未安装，请恢复插件，或重新保存整理设置以确认当前插件选择");
            var producers=installed.stream().filter(e->e.image()&&Boolean.TRUE.equals(enabled.get(e.id())))
                .sorted(Comparator.comparingInt(e->{int index=order.indexOf(e.id());return index<0?Integer.MAX_VALUE:index;})).toList();
            if(producers.isEmpty())return null;
            var chosen=producers.get(0);var provider=generators.producer(chosen.pluginId(),chosen.nodeType(),null);
            var parameters=defaults.effective(chosen.nodeType(),Map.of());chosen.implementation().validateConfiguration(parameters);
            var background=CoverStyleSettings.background(Objects.toString(parameters.get("coverBackgroundId"),""));
            var style=provider.implementation().configurationEditor().equals("cover-style")?CoverStyleSettings.fromParameters(parameters)
                :new CoverStyleSettings(CoverStyleSettings.Layout.CLASSIC,CoverStyleSettings.Palette.INK,background);
            return style.withRecipe(new GeneratedImageRecipe(provider.pluginId(),provider.version(),provider.nodeType(),parameters));
        }catch(com.fasterxml.jackson.core.JsonProcessingException invalid){throw new IllegalStateException("整理图片补充配置不可读取");}
    }
}
